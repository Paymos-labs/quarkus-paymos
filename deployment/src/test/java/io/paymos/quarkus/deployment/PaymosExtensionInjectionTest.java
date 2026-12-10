package io.paymos.quarkus.deployment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.paymos.Balance;
import io.paymos.CreateInvoiceRequest;
import io.paymos.Invoice;
import io.paymos.InvoiceStatus;
import io.paymos.PaymentChannelDeposit;
import io.paymos.PaymosClient;
import io.paymos.PaymosException;
import io.paymos.RequestSigner;
import io.paymos.ServerTime;
import io.paymos.WebhookEvent;
import io.paymos.WebhookSignatureException;
import io.paymos.WebhookTimestampException;
import io.paymos.WebhookVerifier;
import io.paymos.quarkus.runtime.PaymosPayout;
import io.paymos.quarkus.runtime.PaymosRuntimeConfig;
import io.paymos.quarkus.runtime.PaymosWebhookHelper;
import io.paymos.quarkus.runtime.PaymosWebhookPayloadTooLargeException;
import io.paymos.quarkus.runtime.PaymosWebhookProblem;
import io.paymos.quarkus.runtime.health.PaymosReadinessHealthCheck;
import io.quarkus.test.QuarkusUnitTest;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.Readiness;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

final class PaymosExtensionInjectionTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String PAYMENT_KEY = "pk_test_quarkus_payment";
  private static final String PAYMENT_SECRET = "sk_test_quarkus_payment_secret";
  private static final String PAYOUT_KEY = "rk_test_quarkus_payout";
  private static final String PAYOUT_SECRET = "sk_test_quarkus_payout_secret";
  private static final String WEBHOOK_SECRET = "whsec_test_quarkus_secret";
  private static final long FIXED_SERVER_TIME = 1735689600L;

  private static final AtomicReference<CapturedRequest> LAST_REQUEST = new AtomicReference<>();
  private static final AtomicBoolean FAIL_TIME_ENDPOINT = new AtomicBoolean(false);
  private static final HttpServer SERVER = startLoopbackServer();

  @RegisterExtension
  static final QuarkusUnitTest TEST =
      new QuarkusUnitTest()
          .withEmptyApplication()
          .overrideRuntimeConfigKey("paymos.api-key", PAYMENT_KEY)
          .overrideRuntimeConfigKey("paymos.api-secret", PAYMENT_SECRET)
          .overrideRuntimeConfigKey("paymos.payout.api-key", PAYOUT_KEY)
          .overrideRuntimeConfigKey("paymos.payout.api-secret", PAYOUT_SECRET)
          .overrideRuntimeConfigKey("paymos.webhook.secret", WEBHOOK_SECRET)
          .overrideRuntimeConfigKey("paymos.webhook.tolerance", "5m")
          .overrideRuntimeConfigKey("paymos.webhook.max-payload-bytes", "4096")
          .overrideRuntimeConfigKey(
              "paymos.base-url", "http://127.0.0.1:" + SERVER.getAddress().getPort())
          .overrideRuntimeConfigKey("paymos.max-retries", "0")
          .overrideRuntimeConfigKey("paymos.retry-base-delay", "10ms")
          .overrideRuntimeConfigKey("paymos.timeout", "5s")
          .overrideRuntimeConfigKey("paymos.health.check-connectivity", "true");

  @Inject PaymosRuntimeConfig config;

  @Inject PaymosClient paymentClient;

  @Inject @PaymosPayout PaymosClient payoutClient;

  @Inject WebhookVerifier webhookVerifier;

  @Inject PaymosWebhookHelper webhookHelper;

  @Inject @Readiness @Any Instance<HealthCheck> readinessChecks;

  @AfterAll
  static void stopServer() {
    SERVER.stop(0);
  }

  @Test
  void defaultPaymentClientCallsServerTimeOverLoopbackHttp() throws Exception {
    setFailTimeEndpoint(false);
    ServerTime time = paymentClient.system.time();
    assertEquals(FIXED_SERVER_TIME, time.serverTime());

    CapturedRequest captured = fetchLastRequest();
    assertNotNull(captured);
    assertEquals("GET", captured.method());
    assertEquals("/v1/time", captured.path());
    assertNotNull(captured.timestamp());
    assertTrue(captured.userAgent().startsWith("paymos-java/"));
    String expectedAuth =
        RequestSigner.authorizationHeader(
            PAYMENT_KEY, PAYMENT_SECRET, captured.timestamp(), "GET", "/v1/time", "", "");
    assertEquals(expectedAuth, captured.authorization());
  }

  @Test
  void defaultPaymentClientCreatesInvoiceWithProductsOverLoopbackHttp() throws Exception {
    Invoice invoice =
        paymentClient.invoices.create(
            CreateInvoiceRequest.builder()
                .projectId("prj_quarkus_1")
                .amount("49.00")
                .currency("USD")
                .externalOrderId("order_quarkus_1")
                .products(
                    List.of(
                        new Invoice.InvoiceProduct("Starter Plan", "Monthly access", 1, "49.00")))
                .build());

    assertEquals("inv_quarkus_1", invoice.invoiceId());
    assertEquals(InvoiceStatus.AWAITING_PAYMENT, invoice.status());
    assertEquals("49.00", invoice.order().amount());
    assertNotNull(invoice.order().products());
    assertEquals(1, invoice.order().products().size());
    assertEquals("Starter Plan", invoice.order().products().get(0).title());

    CapturedRequest captured = fetchLastRequest();
    assertNotNull(captured);
    assertEquals("POST", captured.method());
    assertEquals("/v1/invoices", captured.path());
    String expectedAuth =
        RequestSigner.authorizationHeader(
            PAYMENT_KEY,
            PAYMENT_SECRET,
            captured.timestamp(),
            "POST",
            "/v1/invoices",
            "",
            captured.body());
    assertEquals(expectedAuth, captured.authorization());
  }

  @Test
  void payoutQualifiedClientUsesIsolatedPayoutCredentials() throws Exception {
    assertNotSame(paymentClient, payoutClient);

    List<Balance> balances = payoutClient.balances.get();
    assertEquals(1, balances.size());
    assertEquals("USDT", balances.get(0).currency());
    assertEquals("250.50", balances.get(0).available());

    CapturedRequest captured = fetchLastRequest();
    assertNotNull(captured);
    assertEquals("GET", captured.method());
    assertEquals("/v1/balances", captured.path());
    String expectedAuth =
        RequestSigner.authorizationHeader(
            PAYOUT_KEY, PAYOUT_SECRET, captured.timestamp(), "GET", "/v1/balances", "", "");
    assertEquals(expectedAuth, captured.authorization());
  }

  @Test
  void webhookVerifierAndHelperSupportDirectAndRotatedSignaturesAndTypedDeposit() {
    long ts = 1735689600L;
    Instant now = Instant.ofEpochSecond(ts + 30);
    String depositPayload =
        "{"
            + "\"event_id\":\"evt_quarkus_1\","
            + "\"event_type\":\"payment_channel.deposit.confirmed\","
            + "\"version\":1,"
            + "\"occurred_at\":1735689600,"
            + "\"data\":{"
            + "\"id\":\"pcd_quarkus_1\","
            + "\"payment_channel_id\":\"pc_quarkus_1\","
            + "\"project_id\":\"prj_quarkus_1\","
            + "\"payment_channel_external_id\":\"cust_42\","
            + "\"status\":\"confirmed\","
            + "\"is_final\":true,"
            + "\"is_test\":true,"
            + "\"currency\":\"USDT\","
            + "\"network\":\"TRC20\","
            + "\"chain_id\":728126428,"
            + "\"contract_address\":\"TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t\","
            + "\"gross\":\"100.00\","
            + "\"fee\":\"1.00\","
            + "\"net\":\"99.00\","
            + "\"applied_fee_percent\":1.0,"
            + "\"customer_fee_percent\":0,"
            + "\"tx_hash\":\"0xabc123\","
            + "\"transfer_id\":\"trf_1\","
            + "\"source_address\":\"TFrom1\","
            + "\"destination_address\":\"TDest1\","
            + "\"block_height\":123456,"
            + "\"created_at\":1735689500,"
            + "\"updated_at\":1735689600,"
            + "\"confirmed_at\":1735689600"
            + "}}";
    byte[] rawBytes = depositPayload.getBytes(StandardCharsets.UTF_8);
    String validSig = hmacSha256Hex(WEBHOOK_SECRET, ts + "." + depositPayload);
    String singleHeader = "t=" + ts + ",v1=" + validSig;
    String rotatedHeader = "t=" + ts + ",v1=" + "0".repeat(64) + ",v1=" + validSig;

    assertTrue(webhookVerifier.verify(singleHeader, rawBytes, now));
    assertTrue(webhookHelper.verify(rotatedHeader, rawBytes, now));

    WebhookEvent<JsonNode> jsonEvent = webhookHelper.verifyAndParse(singleHeader, rawBytes, now);
    assertEquals("evt_quarkus_1", jsonEvent.eventId());
    assertEquals("payment_channel.deposit.confirmed", jsonEvent.eventType());

    WebhookEvent<PaymentChannelDeposit> typedEvent =
        webhookHelper.verifyAndParse(rotatedHeader, rawBytes, now, PaymentChannelDeposit.class);
    assertEquals("pcd_quarkus_1", typedEvent.data().id());
    assertEquals("99.00", typedEvent.data().net());
    assertTrue(typedEvent.data().isFinal());

    WebhookEvent<PaymentChannelDeposit> convertedEvent =
        webhookHelper.convertData(jsonEvent, PaymentChannelDeposit.class);
    assertEquals("evt_quarkus_1", convertedEvent.eventId());
    assertEquals("pcd_quarkus_1", convertedEvent.data().id());
    assertEquals("TRC20", convertedEvent.data().network());
    assertTrue(convertedEvent.data().isFinal());
  }

  @Test
  void webhookHelperRejectsBadSignatureStaleTimestampMalformedOversizedAndInvalidJson() {
    long ts = 1735689600L;
    Instant now = Instant.ofEpochSecond(ts);
    String payload =
        "{\"event_id\":\"evt_2\",\"event_type\":\"invoice.paid\",\"version\":1,"
            + "\"occurred_at\":1735689600,\"data\":{\"invoice_id\":\"inv_1\"}}";
    byte[] raw = payload.getBytes(StandardCharsets.UTF_8);
    String validSig = hmacSha256Hex(WEBHOOK_SECRET, ts + "." + payload);

    WebhookSignatureException badSigError =
        assertThrows(
            WebhookSignatureException.class,
            () -> webhookHelper.verifyAndParse("t=" + ts + ",v1=" + "f".repeat(64), raw, now));
    assertFalse(badSigError.getMessage().contains(WEBHOOK_SECRET));
    PaymosWebhookProblem badSigProblem = webhookHelper.toProblemDetails(badSigError);
    assertEquals(401, badSigProblem.status());
    assertEquals("invalid_signature", badSigProblem.code());

    WebhookTimestampException staleError =
        assertThrows(
            WebhookTimestampException.class,
            () ->
                webhookHelper.verifyAndParse(
                    "t=" + ts + ",v1=" + validSig, raw, Instant.ofEpochSecond(ts + 301)));
    PaymosWebhookProblem staleProblem = webhookHelper.toProblemDetails(staleError);
    assertEquals(401, staleProblem.status());
    assertEquals("webhook_timestamp_expired", staleProblem.code());

    assertThrows(
        WebhookSignatureException.class,
        () ->
            webhookHelper.verifyAndParse(
                "t=" + ts + ",t=" + ts + ",v1=" + validSig, raw, now));
    assertThrows(
        WebhookSignatureException.class,
        () -> webhookHelper.verifyAndParse("malformed", raw, now));
    assertThrows(
        WebhookSignatureException.class,
        () -> webhookHelper.verifyAndParse("t=" + ts + ",v1=" + validSig, null, now));

    byte[] oversized = new byte[4097];
    assertFalse(webhookHelper.verify("t=" + ts + ",v1=" + validSig, oversized, now));
    PaymosWebhookPayloadTooLargeException oversizedError =
        assertThrows(
            PaymosWebhookPayloadTooLargeException.class,
            () -> webhookHelper.verifyAndParse("t=" + ts + ",v1=" + validSig, oversized, now));
    assertEquals(4096, oversizedError.maxPayloadBytes());
    assertEquals(4097, oversizedError.actualBytes());
    PaymosWebhookProblem oversizedProblem = webhookHelper.toProblemDetails(oversizedError);
    assertEquals(413, oversizedProblem.status());
    assertEquals("payload_too_large", oversizedProblem.code());

    byte[] nonJson = "not-json".getBytes(StandardCharsets.UTF_8);
    String nonJsonSig = hmacSha256Hex(WEBHOOK_SECRET, ts + ".not-json");
    PaymosException invalidJsonError =
        assertThrows(
            PaymosException.class,
            () -> webhookHelper.verifyAndParse("t=" + ts + ",v1=" + nonJsonSig, nonJson, now));
    PaymosWebhookProblem invalidJsonProblem = webhookHelper.toProblemDetails(invalidJsonError);
    assertEquals(400, invalidJsonProblem.status());
    assertEquals("invalid_payload", invalidJsonProblem.code());
  }

  @Test
  void readinessHealthCheckReportsLiveStatusWithoutLeakingSecrets() throws Exception {
    HealthCheck paymosCheck = findPaymosHealthCheck();
    assertNotNull(paymosCheck, "PaymosReadinessHealthCheck should be registered");

    setFailTimeEndpoint(false);
    HealthCheckResponse upResponse = paymosCheck.call();
    assertEquals(HealthCheckResponse.Status.UP, upResponse.getStatus());
    assertEquals(PaymosReadinessHealthCheck.HEALTH_CHECK_NAME, upResponse.getName());
    Map<String, Object> data = upResponse.getData().orElseThrow();
    assertEquals(true, data.get("paymentConfigured"));
    assertEquals(true, data.get("payoutConfigured"));
    assertEquals(true, data.get("webhookConfigured"));
    assertEquals(true, data.get("connectivityCheck"));
    assertEquals(FIXED_SERVER_TIME, data.get("serverTime"));
    assertNoSecretsLeaked(upResponse);

    try {
      setFailTimeEndpoint(true);
      HealthCheckResponse downResponse = paymosCheck.call();
      assertEquals(HealthCheckResponse.Status.DOWN, downResponse.getStatus());
      Map<String, Object> downData = downResponse.getData().orElseThrow();
      assertEquals("api_error", downData.get("reason"));
      assertEquals(503L, downData.get("status"));
      assertEquals("unavailable", downData.get("kind"));
      assertFalse(downResponse.toString().contains("sk_internal"));
      assertNoSecretsLeaked(downResponse);
    } finally {
      setFailTimeEndpoint(false);
    }
  }

  private HealthCheck findPaymosHealthCheck() {
    for (HealthCheck check : readinessChecks) {
      if (PaymosReadinessHealthCheck.HEALTH_CHECK_NAME.equals(check.call().getName())) {
        return check;
      }
    }
    return null;
  }

  private CapturedRequest fetchLastRequest() throws Exception {
    HttpClient client = HttpClient.newHttpClient();
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(config.baseUrl() + "/__test/last-request")).GET().build();
    HttpResponse<String> response =
        client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    assertEquals(200, response.statusCode());
    return JSON.readValue(response.body(), CapturedRequest.class);
  }

  private void setFailTimeEndpoint(boolean fail) throws Exception {
    HttpClient client = HttpClient.newHttpClient();
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(config.baseUrl() + "/__test/fail-time"))
            .POST(HttpRequest.BodyPublishers.ofString(Boolean.toString(fail)))
            .build();
    HttpResponse<String> response =
        client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    assertEquals(200, response.statusCode());
  }

  private static void assertNoSecretsLeaked(HealthCheckResponse response) {
    String serialized = response.toString();
    assertFalse(serialized.contains(PAYMENT_KEY));
    assertFalse(serialized.contains(PAYMENT_SECRET));
    assertFalse(serialized.contains(PAYOUT_KEY));
    assertFalse(serialized.contains(PAYOUT_SECRET));
    assertFalse(serialized.contains(WEBHOOK_SECRET));
    assertFalse(serialized.contains("127.0.0.1"));
  }

  private static HttpServer startLoopbackServer() {
    try {
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext(
          "/__test/last-request",
          exchange -> {
            CapturedRequest captured = LAST_REQUEST.get();
            String json = captured == null ? "null" : JSON.writeValueAsString(captured);
            writeJson(exchange, 200, json);
          });
      server.createContext(
          "/__test/fail-time",
          exchange -> {
            String body =
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8).trim();
            FAIL_TIME_ENDPOINT.set(Boolean.parseBoolean(body));
            writeJson(exchange, 200, "{\"ok\":true}");
          });
      server.createContext(
          "/v1/time",
          exchange -> {
            recordRequest(exchange);
            if (FAIL_TIME_ENDPOINT.get()) {
              writeJson(
                  exchange,
                  503,
                  "{\"type\":\"https://paymos.io/docs/errors/codes#service_unavailable\","
                      + "\"title\":\"Service Unavailable\",\"status\":503,"
                      + "\"detail\":\"Upstream maintenance sk_internal\",\"code\":\"service_unavailable\"}");
              return;
            }
            writeJson(exchange, 200, "{\"server_time\":" + FIXED_SERVER_TIME + "}");
          });
      server.createContext(
          "/v1/invoices",
          exchange -> {
            recordRequest(exchange);
            writeJson(
                exchange,
                201,
                "{\"invoice_id\":\"inv_quarkus_1\",\"project_id\":\"prj_quarkus_1\","
                    + "\"status\":\"awaiting_payment\",\"is_final\":false,\"is_test\":true,"
                    + "\"payment_url\":\"https://pay.paymos.io/i/inv_quarkus_1\","
                    + "\"order\":{\"external_id\":\"order_quarkus_1\",\"amount\":\"49.00\","
                    + "\"currency\":\"USD\",\"products\":[{\"title\":\"Starter Plan\","
                    + "\"description\":\"Monthly access\",\"quantity\":1,\"unit_amount\":\"49.00\"}]},"
                    + "\"created_at\":1735689600,\"updated_at\":1735689600}");
          });
      server.createContext(
          "/v1/balances",
          exchange -> {
            recordRequest(exchange);
            writeJson(
                exchange,
                200,
                "[{\"currency\":\"USDT\",\"available\":\"250.50\"}]");
          });
      server.start();
      return server;
    } catch (IOException error) {
      throw new IllegalStateException("Failed to start loopback HTTP test server", error);
    }
  }

  private static void recordRequest(com.sun.net.httpserver.HttpExchange exchange)
      throws IOException {
    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    LAST_REQUEST.set(
        new CapturedRequest(
            exchange.getRequestMethod(),
            exchange.getRequestURI().getRawPath(),
            exchange.getRequestHeaders().getFirst("Authorization"),
            exchange.getRequestHeaders().getFirst("X-Request-Timestamp"),
            exchange.getRequestHeaders().getFirst("User-Agent"),
            body));
  }

  private static void writeJson(
      com.sun.net.httpserver.HttpExchange exchange, int status, String json) throws IOException {
    byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, bytes.length);
    exchange.getResponseBody().write(bytes);
    exchange.close();
  }

  private static String hmacSha256Hex(String secret, String message) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
    } catch (Exception error) {
      throw new IllegalStateException(error);
    }
  }

  private record CapturedRequest(
      String method,
      String path,
      String authorization,
      String timestamp,
      String userAgent,
      String body) {}
}
