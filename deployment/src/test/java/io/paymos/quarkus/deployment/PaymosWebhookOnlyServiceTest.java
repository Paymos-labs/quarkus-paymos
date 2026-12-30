package io.paymos.quarkus.deployment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import io.paymos.WebhookEvent;
import io.paymos.WebhookVerifier;
import io.paymos.quarkus.runtime.PaymosRuntimeConfig;
import io.paymos.quarkus.runtime.PaymosWebhookEnvironmentMismatchException;
import io.paymos.quarkus.runtime.PaymosWebhookHelper;
import io.paymos.quarkus.runtime.PaymosWebhookProblem;
import io.paymos.quarkus.runtime.PaymosWebhookVerifierProducer;
import io.paymos.quarkus.runtime.health.PaymosReadinessHealthCheck;
import io.quarkus.test.QuarkusUnitTest;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.Readiness;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

final class PaymosWebhookOnlyServiceTest {

  private static final String SECRET = "whsec_webhook_only_service";

  @RegisterExtension
  static final QuarkusUnitTest TEST =
      new QuarkusUnitTest()
          .withApplicationRoot(
              jar ->
                  jar.addAsResource(
                      new StringAsset("paymos.webhook.secret=" + SECRET + "\n"),
                      "application.properties"));

  @Inject PaymosWebhookHelper webhookHelper;

  @Inject @Readiness @Any Instance<HealthCheck> readinessChecks;

  @Test
  void webhookOnlyServiceBootsVerifiesAndReportsUpWithoutApiCredentials() throws Exception {
    long ts = 1735689600L;
    String payload =
        "{\"event_id\":\"evt_only_1\",\"event_type\":\"invoice.paid\",\"version\":1,"
            + "\"occurred_at\":1735689600,\"data\":{\"invoice_id\":\"inv_only_1\"}}";
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    String sig =
        HexFormat.of()
            .formatHex(mac.doFinal((ts + "." + payload).getBytes(StandardCharsets.UTF_8)));

    assertTrue(
        webhookHelper.verify(
            "t=" + ts + ",v1=" + sig,
            payload.getBytes(StandardCharsets.UTF_8),
            Instant.ofEpochSecond(ts)));

    HealthCheckResponse paymosResponse = null;
    for (HealthCheck check : readinessChecks) {
      HealthCheckResponse response = check.call();
      if (PaymosReadinessHealthCheck.HEALTH_CHECK_NAME.equals(response.getName())) {
        paymosResponse = response;
        break;
      }
    }
    assertNotNull(paymosResponse);
    assertEquals(HealthCheckResponse.Status.UP, paymosResponse.getStatus());
    Map<String, Object> data = paymosResponse.getData().orElseThrow();
    assertEquals(false, data.get("paymentConfigured"));
    assertEquals(false, data.get("payoutConfigured"));
    assertEquals(true, data.get("webhookConfigured"));
    assertEquals(false, data.get("connectivityCheck"));

    // Generic unprefixed whsec_* remains backwards compatible in verifyAndParse without is_test
    WebhookEvent<JsonNode> parsedGeneric =
        webhookHelper.verifyAndParse(
            "t=" + ts + ",v1=" + sig,
            payload.getBytes(StandardCharsets.UTF_8),
            Instant.ofEpochSecond(ts));
    assertEquals("evt_only_1", parsedGeneric.eventId());
  }

  @Test
  void webhookOnlyExplicitLiveAndTestPrefixesEnforceStrictBooleanIsTestParity() throws Exception {
    long ts = 1735689600L;
    Instant now = Instant.ofEpochSecond(ts);

    // 1. Webhook-only whsec_live_* accepts is_test=false and rejects true/missing/non-boolean with 403
    String liveSecret = "whsec_live_webhook_only_001";
    PaymosWebhookHelper liveHelper = webhookOnlyHelper(liveSecret);

    String liveOkPayload =
        "{\"event_id\":\"evt_wh_live_ok\",\"event_type\":\"invoice.paid\",\"version\":1,"
            + "\"occurred_at\":1735689600,\"data\":{\"invoice_id\":\"inv_live_1\",\"is_test\":false}}";
    String liveOkSig = sign(liveSecret, ts, liveOkPayload);
    assertTrue(
        liveHelper.verify(liveOkSig, liveOkPayload.getBytes(StandardCharsets.UTF_8), now));
    assertEquals(
        "evt_wh_live_ok",
        liveHelper
            .verifyAndParse(liveOkSig, liveOkPayload.getBytes(StandardCharsets.UTF_8), now)
            .eventId());

    for (String badData :
        List.of(
            "{\"invoice_id\":\"inv_1\",\"is_test\":true}",
            "{\"invoice_id\":\"inv_1\"}",
            "{\"invoice_id\":\"inv_1\",\"is_test\":null}",
            "{\"invoice_id\":\"inv_1\",\"is_test\":\"false\"}",
            "{\"invoice_id\":\"inv_1\",\"is_test\":0}")) {
      String badPayload =
          "{\"event_id\":\"evt_wh_live_bad\",\"event_type\":\"invoice.paid\",\"version\":1,"
              + "\"occurred_at\":1735689600,\"data\":"
              + badData
              + "}";
      byte[] badBytes = badPayload.getBytes(StandardCharsets.UTF_8);
      String badSig = sign(liveSecret, ts, badPayload);

      assertFalse(liveHelper.verify(badSig, badBytes, now));
      PaymosWebhookEnvironmentMismatchException err =
          assertThrows(
              PaymosWebhookEnvironmentMismatchException.class,
              () -> liveHelper.verifyAndParse(badSig, badBytes, now));
      PaymosWebhookProblem problem = liveHelper.toProblemDetails(err);
      assertEquals(403, problem.status());
      assertEquals("environment_mismatch", problem.code());
    }

    // 2. Webhook-only whsec_test_* accepts is_test=true and rejects false/missing/non-boolean with 403
    String testSecret = "whsec_test_webhook_only_002";
    PaymosWebhookHelper testHelper = webhookOnlyHelper(testSecret);

    String testOkPayload =
        "{\"event_id\":\"evt_wh_test_ok\",\"event_type\":\"invoice.paid\",\"version\":1,"
            + "\"occurred_at\":1735689600,\"data\":{\"invoice_id\":\"inv_test_1\",\"is_test\":true}}";
    String testOkSig = sign(testSecret, ts, testOkPayload);
    assertTrue(
        testHelper.verify(testOkSig, testOkPayload.getBytes(StandardCharsets.UTF_8), now));
    assertEquals(
        "evt_wh_test_ok",
        testHelper
            .verifyAndParse(testOkSig, testOkPayload.getBytes(StandardCharsets.UTF_8), now)
            .eventId());

    for (String badData :
        List.of(
            "{\"invoice_id\":\"inv_2\",\"is_test\":false}",
            "{\"invoice_id\":\"inv_2\"}",
            "{\"invoice_id\":\"inv_2\",\"is_test\":\"true\"}",
            "{\"invoice_id\":\"inv_2\",\"is_test\":1}")) {
      String badPayload =
          "{\"event_id\":\"evt_wh_test_bad\",\"event_type\":\"invoice.paid\",\"version\":1,"
              + "\"occurred_at\":1735689600,\"data\":"
              + badData
              + "}";
      byte[] badBytes = badPayload.getBytes(StandardCharsets.UTF_8);
      String badSig = sign(testSecret, ts, badPayload);

      assertFalse(testHelper.verify(badSig, badBytes, now));
      assertThrows(
          PaymosWebhookEnvironmentMismatchException.class,
          () -> testHelper.verifyAndParse(badSig, badBytes, now));
    }
  }

  private static String sign(String secret, long ts, String payload) throws Exception {
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    String sig =
        HexFormat.of()
            .formatHex(mac.doFinal((ts + "." + payload).getBytes(StandardCharsets.UTF_8)));
    return "t=" + ts + ",v1=" + sig;
  }

  private static PaymosWebhookHelper webhookOnlyHelper(String secret) {
    PaymosRuntimeConfig cfg = webhookOnlyConfig(secret);
    WebhookVerifier verifier = new PaymosWebhookVerifierProducer(cfg).webhookVerifier();
    return new PaymosWebhookHelper(cfg, singleVerifierInstance(verifier));
  }

  private static PaymosRuntimeConfig webhookOnlyConfig(String secret) {
    PaymosRuntimeConfig.PayoutConfig payout =
        new PaymosRuntimeConfig.PayoutConfig() {
          @Override
          public Optional<String> apiKey() {
            return Optional.empty();
          }

          @Override
          public Optional<String> apiSecret() {
            return Optional.empty();
          }
        };
    PaymosRuntimeConfig.WebhookConfig webhook =
        new PaymosRuntimeConfig.WebhookConfig() {
          @Override
          public Optional<String> secret() {
            return Optional.of(secret);
          }

          @Override
          public Duration tolerance() {
            return Duration.ofMinutes(5);
          }

          @Override
          public int maxPayloadBytes() {
            return 1048576;
          }
        };
    PaymosRuntimeConfig.HealthRuntimeConfig health =
        new PaymosRuntimeConfig.HealthRuntimeConfig() {
          @Override
          public boolean checkConnectivity() {
            return false;
          }

          @Override
          public Duration connectivityTimeout() {
            return Duration.ofSeconds(5);
          }
        };
    return new PaymosRuntimeConfig() {
      @Override
      public Optional<String> apiKey() {
        return Optional.empty();
      }

      @Override
      public Optional<String> apiSecret() {
        return Optional.empty();
      }

      @Override
      public String baseUrl() {
        return "https://api.paymos.io";
      }

      @Override
      public int maxRetries() {
        return 2;
      }

      @Override
      public Duration retryBaseDelay() {
        return Duration.ofMillis(150);
      }

      @Override
      public Duration timeout() {
        return Duration.ofSeconds(30);
      }

      @Override
      public int maxResponseBytes() {
        return 10485760;
      }

      @Override
      public PayoutConfig payout() {
        return payout;
      }

      @Override
      public WebhookConfig webhook() {
        return webhook;
      }

      @Override
      public HealthRuntimeConfig health() {
        return health;
      }
    };
  }

  @SuppressWarnings("unchecked")
  private static Instance<WebhookVerifier> singleVerifierInstance(WebhookVerifier verifier) {
    ClassLoader loader = PaymosWebhookOnlyServiceTest.class.getClassLoader();
    Object handleProxy =
        Proxy.newProxyInstance(
            loader,
            new Class<?>[] {Instance.Handle.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "get" -> verifier;
                  case "getBean", "destroy", "close" -> null;
                  case "toString" -> "StubHandle";
                  case "hashCode" -> System.identityHashCode(proxy);
                  case "equals" -> proxy == args[0];
                  default -> null;
                });
    return (Instance<WebhookVerifier>)
        Proxy.newProxyInstance(
            loader,
            new Class<?>[] {Instance.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "isUnsatisfied", "isAmbiguous" -> Boolean.FALSE;
                  case "isResolvable" -> Boolean.TRUE;
                  case "getHandle" -> handleProxy;
                  case "get" -> verifier;
                  case "toString" -> "StubInstance";
                  case "hashCode" -> System.identityHashCode(proxy);
                  case "equals" -> proxy == args[0];
                  default -> null;
                });
  }
}
