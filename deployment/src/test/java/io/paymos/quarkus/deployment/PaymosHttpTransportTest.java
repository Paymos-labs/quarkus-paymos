package io.paymos.quarkus.deployment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.paymos.PaymosClient;
import io.paymos.PaymosException;
import io.paymos.quarkus.runtime.PaymosHttpTransport;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

final class PaymosHttpTransportTest {

  @Test
  void rejectsHttpClientsWithRedirectsEnabledOrInvalidSizeCap() {
    HttpClient normalRedirectClient =
        HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
    assertThrows(
        IllegalArgumentException.class, () -> new PaymosHttpTransport(normalRedirectClient));

    HttpClient alwaysRedirectClient =
        HttpClient.newBuilder().followRedirects(HttpClient.Redirect.ALWAYS).build();
    assertThrows(
        IllegalArgumentException.class, () -> new PaymosHttpTransport(alwaysRedirectClient, 1024));

    assertThrows(
        IllegalArgumentException.class, () -> new PaymosHttpTransport(Duration.ofSeconds(5), 0));
    assertThrows(
        IllegalArgumentException.class, () -> new PaymosHttpTransport(Duration.ofSeconds(5), -10));
  }

  @Test
  void boundedBodyHandlerHandlesMalformedOverflowingAndOversizedContentLength() {
    HttpResponse.BodyHandler<String> handler = PaymosHttpTransport.boundedBodyHandler(16);

    for (String rawHeader : List.of("not-a-number", "99999999999999999999999999", "-5")) {
      HttpResponse.BodySubscriber<String> subscriber =
          handler.apply(responseInfoWithContentLength(rawHeader));
      AtomicBoolean cancelled = new AtomicBoolean(false);
      subscriber.onSubscribe(new TrackingSubscription(cancelled));
      subscriber.onNext(List.of(ByteBuffer.wrap("{\"ok\":true}".getBytes(StandardCharsets.UTF_8))));
      subscriber.onComplete();
      assertFalse(cancelled.get());
      assertEquals("{\"ok\":true}", subscriber.getBody().toCompletableFuture().join());
    }

    // Overflowing Content-Length with actual body exceeding 16 bytes still fails via streaming cap.
    HttpResponse.BodySubscriber<String> overflowOversized =
        handler.apply(responseInfoWithContentLength("99999999999999999999999999"));
    AtomicBoolean overflowCancelled = new AtomicBoolean(false);
    overflowOversized.onSubscribe(new TrackingSubscription(overflowCancelled));
    overflowOversized.onNext(
        List.of(ByteBuffer.wrap("0123456789abcdefX".getBytes(StandardCharsets.UTF_8))));
    assertTrue(overflowCancelled.get());
    CompletionException streamFailure =
        assertThrows(
            CompletionException.class,
            () -> overflowOversized.getBody().toCompletableFuture().join());
    assertInstanceOf(PaymosException.class, streamFailure.getCause());

    // Valid numeric Content-Length above cap rejects immediately on subscribe.
    HttpResponse.BodySubscriber<String> declaredOversized =
        handler.apply(responseInfoWithContentLength("500"));
    AtomicBoolean declaredCancelled = new AtomicBoolean(false);
    declaredOversized.onSubscribe(new TrackingSubscription(declaredCancelled));
    assertTrue(declaredCancelled.get());
    CompletionException declaredFailure =
        assertThrows(
            CompletionException.class,
            () -> declaredOversized.getBody().toCompletableFuture().join());
    assertInstanceOf(PaymosException.class, declaredFailure.getCause());
  }

  @Test
  void synchronousOnErrorAndThrowingCancelPreservePaymosException() {
    HttpResponse.BodyHandler<String> handler = PaymosHttpTransport.boundedBodyHandler(16);

    // RejectingBodySubscriber: synchronous onError during cancel() must not overwrite PaymosException.
    HttpResponse.BodySubscriber<String> rejectingSyncErr =
        handler.apply(responseInfoWithContentLength("500"));
    rejectingSyncErr.onSubscribe(
        new Flow.Subscription() {
          @Override
          public void request(long n) {}

          @Override
          public void cancel() {
            rejectingSyncErr.onError(new IOException("Stream 1 cancelled"));
          }
        });
    CompletionException rejectingSyncFailure =
        assertThrows(
            CompletionException.class,
            () -> rejectingSyncErr.getBody().toCompletableFuture().join());
    assertInstanceOf(PaymosException.class, rejectingSyncFailure.getCause());

    // RejectingBodySubscriber: throwing cancel() must not leave body future hanging.
    HttpResponse.BodySubscriber<String> rejectingThrow =
        handler.apply(responseInfoWithContentLength("500"));
    rejectingThrow.onSubscribe(
        new Flow.Subscription() {
          @Override
          public void request(long n) {}

          @Override
          public void cancel() {
            throw new RuntimeException("cancel failure");
          }
        });
    CompletionException rejectingThrowFailure =
        assertThrows(
            CompletionException.class,
            () -> rejectingThrow.getBody().toCompletableFuture().join());
    assertInstanceOf(PaymosException.class, rejectingThrowFailure.getCause());

    // BoundedStringBodySubscriber: synchronous onError during cancel() must not overwrite PaymosException.
    HttpResponse.BodySubscriber<String> streamingSyncErr =
        handler.apply(responseInfoWithContentLength("16"));
    streamingSyncErr.onSubscribe(
        new Flow.Subscription() {
          @Override
          public void request(long n) {}

          @Override
          public void cancel() {
            streamingSyncErr.onError(new IOException("Stream 1 cancelled"));
          }
        });
    streamingSyncErr.onNext(
        List.of(ByteBuffer.wrap("0123456789abcdefX".getBytes(StandardCharsets.UTF_8))));
    CompletionException streamingSyncFailure =
        assertThrows(
            CompletionException.class,
            () -> streamingSyncErr.getBody().toCompletableFuture().join());
    assertInstanceOf(PaymosException.class, streamingSyncFailure.getCause());

    // BoundedStringBodySubscriber: throwing cancel() must not hang or mask PaymosException.
    HttpResponse.BodySubscriber<String> streamingThrow =
        handler.apply(responseInfoWithContentLength("16"));
    streamingThrow.onSubscribe(
        new Flow.Subscription() {
          @Override
          public void request(long n) {}

          @Override
          public void cancel() {
            throw new RuntimeException("cancel failure");
          }
        });
    streamingThrow.onNext(
        List.of(ByteBuffer.wrap("0123456789abcdefX".getBytes(StandardCharsets.UTF_8))));
    CompletionException streamingThrowFailure =
        assertThrows(
            CompletionException.class,
            () -> streamingThrow.getBody().toCompletableFuture().join());
    assertInstanceOf(PaymosException.class, streamingThrowFailure.getCause());
  }

  @Test
  void subscriberHonorsReactiveStreamsRulesDuplicateSubscribeDirectBuffersAndIdempotency() {
    HttpResponse.BodyHandler<String> handler = PaymosHttpTransport.boundedBodyHandler(64);
    HttpResponse.BodySubscriber<String> subscriber =
        handler.apply(responseInfoWithContentLength("64"));

    // Null arguments before terminal state must throw NPE and must NOT poison done state.
    assertThrows(NullPointerException.class, () -> subscriber.onSubscribe(null));
    assertThrows(NullPointerException.class, () -> subscriber.onNext(null));
    assertThrows(NullPointerException.class, () -> subscriber.onError(null));

    AtomicBoolean firstCancelled = new AtomicBoolean(false);
    AtomicLong firstRequested = new AtomicLong(0);
    subscriber.onSubscribe(
        new Flow.Subscription() {
          @Override
          public void request(long n) {
            firstRequested.addAndGet(n);
          }

          @Override
          public void cancel() {
            firstCancelled.set(true);
          }
        });
    assertEquals(Long.MAX_VALUE, firstRequested.get());
    assertFalse(firstCancelled.get());

    // Duplicate onSubscribe cancels second subscription without requesting.
    AtomicBoolean secondCancelled = new AtomicBoolean(false);
    AtomicLong secondRequested = new AtomicLong(0);
    subscriber.onSubscribe(
        new Flow.Subscription() {
          @Override
          public void request(long n) {
            secondRequested.addAndGet(n);
          }

          @Override
          public void cancel() {
            secondCancelled.set(true);
          }
        });
    assertTrue(secondCancelled.get());
    assertEquals(0L, secondRequested.get());

    // Direct, read-only, and sliced ByteBuffers decode cleanly.
    byte[] part1 = "{\"hello\":".getBytes(StandardCharsets.UTF_8);
    ByteBuffer direct = ByteBuffer.allocateDirect(part1.length);
    direct.put(part1).flip();

    // Passing a list containing a null element must be failure-atomic: throw NPE without consuming
    // earlier ByteBuffers or inflating totalBytes.
    ByteBuffer untouched = ByteBuffer.wrap("PREFIX".getBytes(StandardCharsets.UTF_8));
    assertThrows(
        NullPointerException.class, () -> subscriber.onNext(Arrays.asList(untouched, null)));
    assertEquals(6, untouched.remaining());

    byte[] part2Padded = "XX\"world\"}YY".getBytes(StandardCharsets.UTF_8);
    ByteBuffer readOnlySlice =
        ByteBuffer.wrap(part2Padded, 2, part2Padded.length - 4).slice().asReadOnlyBuffer();

    subscriber.onNext(List.of(direct, readOnlySlice));
    subscriber.onComplete();

    // Post-terminal idempotency, null checks, and late onSubscribe cancellation.
    subscriber.onComplete();
    subscriber.onNext(List.of(ByteBuffer.wrap("ignored".getBytes(StandardCharsets.UTF_8))));
    assertThrows(NullPointerException.class, () -> subscriber.onSubscribe(null));
    assertThrows(NullPointerException.class, () -> subscriber.onNext(null));
    assertThrows(
        NullPointerException.class,
        () -> subscriber.onNext(Arrays.asList((ByteBuffer) null)));
    assertThrows(NullPointerException.class, () -> subscriber.onError(null));

    AtomicBoolean postCompleteCancelled = new AtomicBoolean(false);
    AtomicLong postCompleteRequested = new AtomicLong(0);
    subscriber.onSubscribe(
        new Flow.Subscription() {
          @Override
          public void request(long n) {
            postCompleteRequested.addAndGet(n);
          }

          @Override
          public void cancel() {
            postCompleteCancelled.set(true);
          }
        });
    assertTrue(postCompleteCancelled.get());
    assertEquals(0L, postCompleteRequested.get());

    assertEquals("{\"hello\":\"world\"}", subscriber.getBody().toCompletableFuture().join());

    // RejectingBodySubscriber also enforces null checks including null elements.
    HttpResponse.BodySubscriber<String> rejecting =
        handler.apply(responseInfoWithContentLength("1000"));
    assertThrows(NullPointerException.class, () -> rejecting.onSubscribe(null));
    assertThrows(NullPointerException.class, () -> rejecting.onNext(null));
    assertThrows(
        NullPointerException.class,
        () -> rejecting.onNext(Arrays.asList((ByteBuffer) null)));
    assertThrows(NullPointerException.class, () -> rejecting.onError(null));
  }

  @Test
  void concurrentOnNextAndOnErrorCompleteCleanlyWithoutRaceErrors() throws Exception {
    HttpResponse.BodyHandler<String> handler = PaymosHttpTransport.boundedBodyHandler(1024);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      for (int i = 0; i < 200; i++) {
        HttpResponse.BodySubscriber<String> subscriber =
            handler.apply(responseInfoWithContentLength("1024"));
        subscriber.onSubscribe(new TrackingSubscription(new AtomicBoolean(false)));
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);

        Future<?> writer =
            pool.submit(
                () -> {
                  ready.countDown();
                  awaitUninterruptibly(start);
                  for (int chunk = 0; chunk < 10; chunk++) {
                    subscriber.onNext(
                        List.of(ByteBuffer.wrap("abcdefgh".getBytes(StandardCharsets.UTF_8))));
                  }
                  subscriber.onComplete();
                });
        Future<?> failer =
            pool.submit(
                () -> {
                  ready.countDown();
                  awaitUninterruptibly(start);
                  subscriber.onError(new IOException("concurrent reset"));
                });

        assertTrue(ready.await(5, TimeUnit.SECONDS));
        start.countDown();
        writer.get(5, TimeUnit.SECONDS);
        failer.get(5, TimeUnit.SECONDS);
        assertTrue(subscriber.getBody().toCompletableFuture().isDone());
        if (subscriber.getBody().toCompletableFuture().isCompletedExceptionally()) {
          CompletionException ex =
              assertThrows(
                  CompletionException.class,
                  () -> subscriber.getBody().toCompletableFuture().join());
          assertInstanceOf(IOException.class, ex.getCause());
        } else {
          assertEquals("abcdefgh".repeat(10), subscriber.getBody().toCompletableFuture().join());
        }
      }
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void extremeDurationTimeoutCapsSafelyWithoutOverflow() throws Exception {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/ok",
        exchange -> {
          byte[] bytes = "{\"server_time\":1735689600}".getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        });
    server.start();

    try (PaymosHttpTransport transport =
        new PaymosHttpTransport(Duration.ofSeconds(Long.MAX_VALUE), 4096)) {
      URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/ok");
      PaymosClient.Response response =
          transport.send(
              "GET", uri, Map.of(), new byte[0], Duration.ofSeconds(Long.MAX_VALUE));
      assertEquals(200, response.status());
      assertEquals("{\"server_time\":1735689600}", response.body());
    } finally {
      server.stop(0);
    }
  }

  @Test
  void worksWithSingleThreadedExecutorAndDefaultExecutorWithoutDeadlock() throws Exception {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/ok",
        exchange -> {
          byte[] bytes = "{\"server_time\":1735689600}".getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        });
    server.start();

    ExecutorService singleThread = Executors.newFixedThreadPool(1);
    try {
      URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/ok");

      HttpClient singleThreadClient =
          HttpClient.newBuilder()
              .followRedirects(HttpClient.Redirect.NEVER)
              .executor(singleThread)
              .build();
      PaymosHttpTransport singleThreadTransport = new PaymosHttpTransport(singleThreadClient, 4096);
      PaymosClient.Response singleResp =
          singleThreadTransport.send("GET", uri, Map.of(), new byte[0], Duration.ofSeconds(5));
      assertEquals(200, singleResp.status());
      assertEquals("{\"server_time\":1735689600}", singleResp.body());

      HttpClient defaultExecutorClient =
          HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
      PaymosHttpTransport defaultTransport = new PaymosHttpTransport(defaultExecutorClient, 4096);
      PaymosClient.Response defaultResp =
          defaultTransport.send("GET", uri, Map.of(), new byte[0], Duration.ofSeconds(5));
      assertEquals(200, defaultResp.status());
      assertEquals("{\"server_time\":1735689600}", defaultResp.body());
    } finally {
      singleThread.shutdownNow();
      server.stop(0);
    }
  }

  @Test
  void doesNotFollowRedirectsAndProtectsAuthorizationHeader() throws Exception {
    AtomicBoolean targetHit = new AtomicBoolean(false);
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/redirect",
        exchange -> {
          exchange.getResponseHeaders().add("Location", "/target");
          exchange.sendResponseHeaders(302, -1);
          exchange.close();
        });
    server.createContext(
        "/target",
        exchange -> {
          targetHit.set(true);
          byte[] bytes = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        });
    server.start();

    try (PaymosHttpTransport transport = new PaymosHttpTransport(Duration.ofSeconds(5), 1024)) {
      URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/redirect");
      PaymosClient.Response response =
          transport.send(
              "GET",
              uri,
              Map.of("Authorization", "HMAC-SHA256 pk_test:sig"),
              new byte[0],
              Duration.ofSeconds(5));
      assertEquals(302, response.status());
      assertFalse(targetHit.get(), "Redirect target must never be requested");
    } finally {
      server.stop(0);
    }
  }

  @Test
  void rejectsOversizedFixedLengthAndChunkedResponses() throws Exception {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/fixed-large",
        exchange -> {
          byte[] bytes = "x".repeat(512).getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, bytes.length);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
          } catch (IOException ignored) {
            // Expected when client cancels stream on Content-Length cap.
          }
        });
    server.createContext(
        "/chunked-large",
        exchange -> {
          exchange.sendResponseHeaders(200, 0);
          byte[] chunk = "y".repeat(200).getBytes(StandardCharsets.UTF_8);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(chunk);
            out.flush();
            out.write(chunk);
            out.flush();
          } catch (IOException ignored) {
            // Expected when client aborts stream on size cap.
          }
        });
    server.start();

    try (PaymosHttpTransport transport = new PaymosHttpTransport(Duration.ofSeconds(5), 256)) {
      String base = "http://127.0.0.1:" + server.getAddress().getPort();
      PaymosException fixedError =
          assertThrows(
              PaymosException.class,
              () ->
                  transport.send(
                      "GET",
                      URI.create(base + "/fixed-large"),
                      Map.of(),
                      new byte[0],
                      Duration.ofSeconds(5)));
      assertTrue(fixedError.getMessage().contains("maximum allowed size"));

      PaymosException chunkedError =
          assertThrows(
              PaymosException.class,
              () ->
                  transport.send(
                      "GET",
                      URI.create(base + "/chunked-large"),
                      Map.of(),
                      new byte[0],
                      Duration.ofSeconds(5)));
      assertTrue(chunkedError.getMessage().contains("maximum allowed size"));
    } finally {
      server.stop(0);
    }
  }

  @Test
  void abortsSlowResponseBodyStreamWhenDeadlineExpires() throws Exception {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/slow-body",
        exchange -> {
          exchange.sendResponseHeaders(200, 0);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write("{\"partial\":".getBytes(StandardCharsets.UTF_8));
            out.flush();
            Thread.sleep(2000);
          } catch (Exception ignored) {
            // Expected when client cancels stream on timeout or server stops.
          }
        });
    server.start();

    try (PaymosHttpTransport transport = new PaymosHttpTransport(Duration.ofSeconds(5), 4096)) {
      URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/slow-body");
      assertThrows(
          HttpTimeoutException.class,
          () -> transport.send("GET", uri, Map.of(), new byte[0], Duration.ofMillis(250)));
    } finally {
      server.stop(0);
    }
  }

  private static void awaitUninterruptibly(CountDownLatch latch) {
    try {
      latch.await(5, TimeUnit.SECONDS);
    } catch (InterruptedException ignored) {
      Thread.currentThread().interrupt();
    }
  }

  private static HttpResponse.ResponseInfo responseInfoWithContentLength(String contentLength) {
    HttpHeaders headers =
        HttpHeaders.of(Map.of("Content-Length", List.of(contentLength)), (name, val) -> true);
    return new HttpResponse.ResponseInfo() {
      @Override
      public int statusCode() {
        return 200;
      }

      @Override
      public HttpHeaders headers() {
        return headers;
      }

      @Override
      public HttpClient.Version version() {
        return HttpClient.Version.HTTP_1_1;
      }
    };
  }

  private static final class TrackingSubscription implements Flow.Subscription {
    private final AtomicBoolean cancelled;

    private TrackingSubscription(AtomicBoolean cancelled) {
      this.cancelled = cancelled;
    }

    @Override
    public void request(long n) {}

    @Override
    public void cancel() {
      cancelled.set(true);
    }
  }
}
