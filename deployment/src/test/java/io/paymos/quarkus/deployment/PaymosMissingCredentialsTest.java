package io.paymos.quarkus.deployment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.paymos.PaymosClient;
import io.paymos.WebhookVerifier;
import io.paymos.quarkus.runtime.PaymosPayout;
import io.paymos.quarkus.runtime.PaymosWebhookHelper;
import io.paymos.quarkus.runtime.PaymosWebhookProblem;
import io.paymos.quarkus.runtime.health.PaymosReadinessHealthCheck;
import io.quarkus.test.QuarkusUnitTest;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.Readiness;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

final class PaymosMissingCredentialsTest {

  @RegisterExtension
  static final QuarkusUnitTest TEST = new QuarkusUnitTest().withEmptyApplication();

  @Inject Instance<PaymosClient> paymentClientInstance;

  @Inject @PaymosPayout Instance<PaymosClient> payoutClientInstance;

  @Inject Instance<WebhookVerifier> webhookVerifierInstance;

  @Inject PaymosWebhookHelper webhookHelper;

  @Inject @Readiness @Any Instance<HealthCheck> readinessChecks;

  @Test
  void missingCredentialsFailLazilyWithClearMessages() {
    IllegalStateException paymentError =
        assertThrows(IllegalStateException.class, () -> paymentClientInstance.get());
    assertTrue(paymentError.getMessage().contains("paymos.api-key"));
    assertTrue(paymentError.getMessage().contains("paymos.api-secret"));

    IllegalStateException payoutError =
        assertThrows(IllegalStateException.class, () -> payoutClientInstance.get());
    assertTrue(payoutError.getMessage().contains("paymos.payout.api-key"));
    assertTrue(payoutError.getMessage().contains("paymos.payout.api-secret"));

    IllegalStateException webhookError =
        assertThrows(IllegalStateException.class, () -> webhookVerifierInstance.get());
    assertTrue(webhookError.getMessage().contains("paymos.webhook.secret"));
  }

  @Test
  void webhookHelperFailsClosedAndMasksMissingSecretInProblemDetails() {
    byte[] raw = "{}".getBytes(StandardCharsets.UTF_8);
    Instant now = Instant.ofEpochSecond(1735689600L);

    assertFalse(webhookHelper.verify("t=1735689600,v1=" + "a".repeat(64), raw, now));

    IllegalStateException error =
        assertThrows(
            IllegalStateException.class,
            () -> webhookHelper.verifyAndParse("t=1735689600,v1=" + "a".repeat(64), raw, now));
    PaymosWebhookProblem problem = webhookHelper.toProblemDetails(error);
    assertEquals(401, problem.status());
    assertEquals("invalid_signature", problem.code());
    assertFalse(problem.detail().contains("paymos.webhook.secret"));
  }

  @Test
  void readinessHealthCheckReportsDownWhenNothingIsConfigured() {
    HealthCheckResponse paymosResponse = null;
    for (HealthCheck check : readinessChecks) {
      HealthCheckResponse response = check.call();
      if (PaymosReadinessHealthCheck.HEALTH_CHECK_NAME.equals(response.getName())) {
        paymosResponse = response;
        break;
      }
    }
    assertNotNull(paymosResponse);
    assertEquals(HealthCheckResponse.Status.DOWN, paymosResponse.getStatus());
    Map<String, Object> data = paymosResponse.getData().orElseThrow();
    assertEquals("not_configured", data.get("reason"));
    assertEquals(false, data.get("paymentConfigured"));
    assertEquals(false, data.get("payoutConfigured"));
    assertEquals(false, data.get("webhookConfigured"));
  }
}
