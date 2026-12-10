package io.paymos.quarkus.deployment;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import io.paymos.PaymosClient;
import io.paymos.quarkus.runtime.health.PaymosReadinessHealthCheck;
import io.quarkus.test.QuarkusUnitTest;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.Readiness;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

final class PaymosHealthDisabledTest {

  @RegisterExtension
  static final QuarkusUnitTest TEST =
      new QuarkusUnitTest()
          .withApplicationRoot(
              jar ->
                  jar.addAsResource(
                      new StringAsset(
                          "paymos.health.enabled=false\n"
                              + "paymos.api-key=pk_test_disabled_health\n"
                              + "paymos.api-secret=sk_test_disabled_health\n"
                              + "paymos.webhook.secret=whsec_test_disabled_health\n"
                              + "paymos.health.check-connectivity=false\n"),
                      "application.properties"));

  @Inject PaymosClient client;

  @Inject @Readiness @Any Instance<HealthCheck> readinessChecks;

  @Test
  void readinessCheckIsNotRegisteredWhenDisabledInApplicationProperties() {
    assertNotNull(client);
    boolean found = false;
    for (HealthCheck check : readinessChecks) {
      if (PaymosReadinessHealthCheck.HEALTH_CHECK_NAME.equals(check.call().getName())) {
        found = true;
      }
    }
    assertFalse(found, "PaymosReadinessHealthCheck must not be registered when disabled");
  }
}
