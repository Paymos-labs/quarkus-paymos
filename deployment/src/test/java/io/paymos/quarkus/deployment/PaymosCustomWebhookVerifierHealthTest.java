package io.paymos.quarkus.deployment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import io.paymos.WebhookVerifier;
import io.paymos.quarkus.runtime.health.PaymosReadinessHealthCheck;
import io.quarkus.test.QuarkusUnitTest;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.time.Duration;
import java.util.Map;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.Readiness;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

final class PaymosCustomWebhookVerifierHealthTest {

  @RegisterExtension
  static final QuarkusUnitTest TEST =
      new QuarkusUnitTest()
          .withApplicationRoot(jar -> jar.addClass(CustomWebhookVerifierProducer.class));

  @Inject @Readiness @Any Instance<HealthCheck> readinessChecks;

  @Test
  void readinessReportsUpWhenCustomWebhookVerifierBeanIsProvidedWithoutConfigSecret() {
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

  @ApplicationScoped
  static class CustomWebhookVerifierProducer {
    @Produces
    @Singleton
    WebhookVerifier customWebhookVerifier() {
      return new WebhookVerifier("whsec_custom_producer_override", Duration.ofMinutes(5));
    }
  }
}
