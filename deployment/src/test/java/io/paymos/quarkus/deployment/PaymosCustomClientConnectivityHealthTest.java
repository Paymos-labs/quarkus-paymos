package io.paymos.quarkus.deployment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import io.paymos.PaymosClient;
import io.paymos.quarkus.runtime.health.PaymosReadinessHealthCheck;
import io.quarkus.test.QuarkusUnitTest;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.Readiness;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

final class PaymosCustomClientConnectivityHealthTest {

  private static final long CUSTOM_SERVER_TIME = 1735862400L;

  @RegisterExtension
  static final QuarkusUnitTest TEST =
      new QuarkusUnitTest()
          .withApplicationRoot(jar -> jar.addClass(CustomClientProducer.class))
          .overrideRuntimeConfigKey("paymos.health.check-connectivity", "true");

  @Inject @Readiness @Any Instance<HealthCheck> readinessChecks;

  @Test
  void readinessProbesCustomPaymosClientBeanWhenConnectivityCheckIsEnabled() {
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
    assertEquals(true, data.get("paymentConfigured"));
    assertEquals(false, data.get("payoutConfigured"));
    assertEquals(true, data.get("connectivityCheck"));
    assertEquals(CUSTOM_SERVER_TIME, data.get("serverTime"));
  }

  @ApplicationScoped
  static class CustomClientProducer {
    @Produces
    @Singleton
    PaymosClient customPaymosClient() {
      return new PaymosClient(
          "pk_test_custom_bean",
          "sk_test_custom_bean",
          "https://api.paymos.io",
          (method, uri, headers, body, timeout) ->
              new PaymosClient.Response(
                  200, "{\"server_time\":" + CUSTOM_SERVER_TIME + "}", Map.of()),
          Clock.systemUTC(),
          0,
          Duration.ZERO,
          Duration.ofSeconds(5));
    }
  }
}
