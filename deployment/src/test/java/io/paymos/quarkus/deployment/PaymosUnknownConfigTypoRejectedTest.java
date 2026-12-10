package io.paymos.quarkus.deployment;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import io.quarkus.test.QuarkusUnitTest;
import io.smallrye.config.ConfigValidationException;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

final class PaymosUnknownConfigTypoRejectedTest {

  @RegisterExtension
  static final QuarkusUnitTest TEST =
      new QuarkusUnitTest()
          .withApplicationRoot(
              jar ->
                  jar.addAsResource(
                      new StringAsset("paymos.unknown-key=1\n"), "application.properties"))
          .assertException(
              throwable -> {
                Throwable current = throwable;
                boolean found = false;
                while (current != null) {
                  if (current instanceof ConfigValidationException
                      && current.getMessage() != null
                      && current.getMessage().contains("paymos.unknown-key")) {
                    found = true;
                    break;
                  }
                  current = current.getCause();
                }
                assertTrue(
                    found,
                    "Expected ConfigValidationException mentioning paymos.unknown-key, got: "
                        + throwable);
              });

  @Test
  void shouldNotStartWithUnknownPaymosProperty() {
    fail("Quarkus startup should have failed on unknown paymos.unknown-key property");
  }
}
