package io.paymos.quarkus.deployment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import io.paymos.quarkus.runtime.health.PaymosReadinessHealthCheck;
import io.quarkus.test.QuarkusUnitTest;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.util.Map;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.Readiness;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

final class PaymosPartialCredentialsHealthTest {

  @RegisterExtension
  static final QuarkusUnitTest TEST =
      new QuarkusUnitTest()
          .withApplicationRoot(
              jar ->
                  jar.addAsResource(
                      new StringAsset(
                          "paymos.api-key=pk_test_partial_only\n"
                              + "paymos.webhook.secret=whsec_configured\n"),
                      "application.properties"));

  @Inject @Readiness @Any Instance<HealthCheck> readinessChecks;

  @Test
  void partialCredentialsAlwaysReportDownEvenWhenWebhookIsConfigured() {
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
    assertEquals("incomplete_credentials", data.get("reason"));
    assertEquals(false, data.get("paymentConfigured"));
    assertEquals(true, data.get("webhookConfigured"));
  }
}
