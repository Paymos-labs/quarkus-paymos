package io.paymos.quarkus.runtime;

import io.paymos.PaymosClient;
import io.paymos.PaymosException;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Default {@link PaymosClient.Transport} backed by {@link java.net.http.HttpClient}.
 *
 * <p>Enforces {@link HttpClient.Redirect#NEVER} so signed {@code Authorization} headers are never
 * forwarded across origins, uses a non-blocking thread-safe bounded {@link
 * HttpResponse.BodyHandler} to cap response body size without spawning extra stream threads, and
 * bounds the complete request and body transfer to the configured timeout.
 */
public final class PaymosHttpTransport implements PaymosClient.Transport, AutoCloseable {

  /** Default maximum accepted HTTP response body size (10 MiB). */
  public static final int DEFAULT_MAX_RESPONSE_BYTES = 10 * 1024 * 1024;

  private static final Duration MAX_NANOS_DURATION = Duration.ofSeconds(Integer.MAX_VALUE);
  private static final AtomicInteger THREAD_COUNTER = new AtomicInteger(1);

  private final HttpClient httpClient;
  private final ExecutorService ownedExecutor;
  private final boolean ownsClient;
  private final int maxResponseBytes;

  /**
   * Creates a transport with a dedicated non-redirecting {@link HttpClient} and default 10 MiB
   * response body cap.
   *
   * @param connectTimeout TCP/TLS connect timeout
   */
  public PaymosHttpTransport(Duration connectTimeout) {
    this(connectTimeout, DEFAULT_MAX_RESPONSE_BYTES);
  }

  /**
   * Creates a transport with a dedicated non-redirecting {@link HttpClient}, named daemon executor,
   * and explicit response body byte cap.
   *
   * @param connectTimeout TCP/TLS connect timeout
   * @param maxResponseBytes maximum accepted response body size in bytes
   */
  public PaymosHttpTransport(Duration connectTimeout, int maxResponseBytes) {
    Duration cappedConnectTimeout = capTimeout(connectTimeout);
    this.maxResponseBytes = PaymosConfigValidator.validateMaxResponseBytes(maxResponseBytes);
    this.ownedExecutor = createDaemonExecutor();
    this.httpClient =
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(cappedConnectTimeout)
            .executor(ownedExecutor)
            .build();
    this.ownsClient = true;
  }

  /**
   * Creates a transport delegating to a caller-supplied non-redirecting {@link HttpClient} with the
   * default 10 MiB response body cap.
   *
   * @param httpClient configured HTTP client with {@link HttpClient.Redirect#NEVER}
   */
  public PaymosHttpTransport(HttpClient httpClient) {
    this(httpClient, DEFAULT_MAX_RESPONSE_BYTES);
  }

  /**
   * Creates a transport delegating to a caller-supplied non-redirecting {@link HttpClient} with an
   * explicit response body byte cap.
   *
   * @param httpClient configured HTTP client with {@link HttpClient.Redirect#NEVER}
   * @param maxResponseBytes maximum accepted response body size in bytes
   * @throws IllegalArgumentException if redirect following is enabled on {@code httpClient} or
   *     {@code maxResponseBytes <= 0}
   */
  public PaymosHttpTransport(HttpClient httpClient, int maxResponseBytes) {
    this.httpClient = Objects.requireNonNull(httpClient, "HttpClient is required");
    if (httpClient.followRedirects() != HttpClient.Redirect.NEVER) {
      throw new IllegalArgumentException(
          "HttpClient must disable redirects (HttpClient.Redirect.NEVER)");
    }
    this.maxResponseBytes = PaymosConfigValidator.validateMaxResponseBytes(maxResponseBytes);
    this.ownedExecutor = null;
    this.ownsClient = false;
  }

  /**
   * Creates a non-blocking {@link HttpResponse.BodyHandler} that caps response body size at {@code
   * maxResponseBytes} UTF-8 bytes without allocating extra threads.
   *
   * @param maxResponseBytes maximum permitted response size in bytes
   * @return bounded UTF-8 string body handler
   */
  public static HttpResponse.BodyHandler<String> boundedBodyHandler(int maxResponseBytes) {
    int limit = PaymosConfigValidator.validateMaxResponseBytes(maxResponseBytes);
    return responseInfo -> {
      for (String value : responseInfo.headers().allValues("Content-Length")) {
        try {
          long declared = Long.parseLong(value.strip());
          if (declared > limit) {
            return new RejectingBodySubscriber(limit);
          }
        } catch (NumberFormatException ignored) {
          // Malformed or overflowing Content-Length: enforce cap via streaming byte count.
        }
      }
      return new BoundedStringBodySubscriber(limit);
    };
  }

  @Override
  public PaymosClient.Response send(
      String method, URI uri, Map<String, String> headers, byte[] body, Duration timeout)
      throws Exception {
    Duration cappedTimeout = capTimeout(timeout);
    HttpRequest.Builder builder = HttpRequest.newBuilder(uri).timeout(cappedTimeout);
    headers.forEach(builder::header);
    builder.method(
        method,
        body.length == 0
            ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofByteArray(body));

    CompletableFuture<HttpResponse<String>> pending =
        httpClient.sendAsync(builder.build(), boundedBodyHandler(maxResponseBytes));
    try {
      HttpResponse<String> response =
          pending.get(cappedTimeout.toNanos(), TimeUnit.NANOSECONDS);
      return new PaymosClient.Response(
          response.statusCode(), response.body(), response.headers().map());
    } catch (TimeoutException error) {
      pending.cancel(true);
      throw new HttpTimeoutException("Paymos HTTP response deadline exceeded");
    } catch (InterruptedException error) {
      pending.cancel(true);
      throw error;
    } catch (ExecutionException error) {
      Throwable cause = error.getCause();
      if (cause instanceof Error jvmError) {
        throw jvmError;
      }
      if (cause instanceof Exception exception) {
        throw exception;
      }
      throw error;
    }
  }

  /**
   * Releases the managed {@link HttpClient} (when running on Java 21+ where it implements {@link
   * AutoCloseable}) and always shuts down the owned daemon executor.
   */
  @Override
  public void close() {
    try {
      if (ownsClient && httpClient instanceof AutoCloseable closeable) {
        try {
          closeable.close();
        } catch (Exception ignored) {
          // Best-effort cleanup during CDI container shutdown.
        }
      }
    } finally {
      if (ownedExecutor != null) {
        ownedExecutor.shutdownNow();
      }
    }
  }

  private static Duration capTimeout(Duration timeout) {
    Duration validated = PaymosConfigValidator.validateTimeout(timeout);
    return validated.compareTo(MAX_NANOS_DURATION) > 0 ? MAX_NANOS_DURATION : validated;
  }

  private static PaymosException sizeLimitExceeded(int maxBytes) {
    return new PaymosException(
        "Paymos API response exceeded maximum allowed size (" + maxBytes + " bytes)");
  }

  private static ExecutorService createDaemonExecutor() {
    return Executors.newCachedThreadPool(
        runnable -> {
          Thread thread = new Thread(runnable, "paymos-http-" + THREAD_COUNTER.getAndIncrement());
          thread.setDaemon(true);
          return thread;
        });
  }

  private static final class RejectingBodySubscriber implements HttpResponse.BodySubscriber<String> {
    private final CompletableFuture<String> result = new CompletableFuture<>();

    private RejectingBodySubscriber(int maxBytes) {
      result.completeExceptionally(sizeLimitExceeded(maxBytes));
    }

    @Override
    public CompletionStage<String> getBody() {
      return result;
    }

    @Override
    public void onSubscribe(Flow.Subscription subscription) {
      Objects.requireNonNull(subscription, "subscription");
      try {
        subscription.cancel();
      } catch (RuntimeException ignored) {
        // Result is already completed with PaymosException.
      }
    }

    @Override
    public void onNext(List<ByteBuffer> item) {
      List.copyOf(Objects.requireNonNull(item, "item"));
    }

    @Override
    public void onError(Throwable throwable) {
      Objects.requireNonNull(throwable, "throwable");
    }

    @Override
    public void onComplete() {
      // Result is already completed with PaymosException.
    }
  }

  private static final class BoundedStringBodySubscriber
      implements HttpResponse.BodySubscriber<String> {
    private final Object lock = new Object();
    private final int maxBytes;
    private final CompletableFuture<String> result = new CompletableFuture<>();
    private ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    private Flow.Subscription subscription;
    private long totalBytes;
    private boolean done;

    private BoundedStringBodySubscriber(int maxBytes) {
      this.maxBytes = maxBytes;
    }

    @Override
    public CompletionStage<String> getBody() {
      return result;
    }

    @Override
    public void onSubscribe(Flow.Subscription sub) {
      Objects.requireNonNull(sub, "subscription");
      boolean duplicate;
      synchronized (lock) {
        duplicate = this.subscription != null || this.done;
        if (!duplicate) {
          this.subscription = sub;
        }
      }
      if (duplicate) {
        try {
          sub.cancel();
        } catch (RuntimeException ignored) {
          // Ignore cancel exceptions on duplicate subscriptions.
        }
      } else {
        sub.request(Long.MAX_VALUE);
      }
    }

    @Override
    public void onNext(List<ByteBuffer> items) {
      Objects.requireNonNull(items, "items");
      List<ByteBuffer> buffers = List.copyOf(items);
      boolean overflow = false;
      Flow.Subscription subToCancel = null;
      synchronized (lock) {
        if (done) {
          return;
        }
        for (ByteBuffer item : buffers) {
          int remaining = item.remaining();
          if (remaining == 0) {
            continue;
          }
          if (totalBytes + remaining > maxBytes) {
            done = true;
            buffer = null;
            subToCancel = this.subscription;
            overflow = true;
            break;
          }
          if (item.hasArray()) {
            buffer.write(item.array(), item.arrayOffset() + item.position(), remaining);
            item.position(item.limit());
          } else {
            byte[] chunk = new byte[remaining];
            item.get(chunk);
            buffer.write(chunk, 0, remaining);
          }
          totalBytes += remaining;
        }
      }
      if (overflow) {
        result.completeExceptionally(sizeLimitExceeded(maxBytes));
        if (subToCancel != null) {
          try {
            subToCancel.cancel();
          } catch (RuntimeException ignored) {
            // Result is already completed with PaymosException.
          }
        }
      }
    }

    @Override
    public void onError(Throwable throwable) {
      Objects.requireNonNull(throwable, "throwable");
      boolean shouldComplete;
      synchronized (lock) {
        shouldComplete = !done;
        if (shouldComplete) {
          done = true;
          buffer = null;
        }
      }
      if (shouldComplete) {
        result.completeExceptionally(throwable);
      }
    }

    @Override
    public void onComplete() {
      ByteArrayOutputStream finalBuffer;
      synchronized (lock) {
        if (done) {
          return;
        }
        done = true;
        finalBuffer = buffer;
        buffer = null;
      }
      result.complete(finalBuffer == null ? "" : finalBuffer.toString(StandardCharsets.UTF_8));
    }
  }
}
