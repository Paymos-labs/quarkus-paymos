package io.paymos.quarkus.deployment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.paymos.quarkus.runtime.PaymosWebhookHelper;
import io.paymos.quarkus.runtime.health.PaymosReadinessHealthCheck;
import io.quarkus.test.QuarkusUnitTest;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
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
  }
}
