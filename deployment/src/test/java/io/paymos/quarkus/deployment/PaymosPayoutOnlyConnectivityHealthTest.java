package io.paymos.quarkus.deployment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.sun.net.httpserver.HttpServer;
import io.paymos.quarkus.runtime.health.PaymosReadinessHealthCheck;
import io.quarkus.test.QuarkusUnitTest;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.Readiness;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

final class PaymosPayoutOnlyConnectivityHealthTest {

  private static final long FIXED_TIME = 1735776000L;
  private static final HttpServer SERVER = startServer();

  @RegisterExtension
  static final QuarkusUnitTest TEST =
      new QuarkusUnitTest()
          .withEmptyApplication()
          .overrideRuntimeConfigKey("paymos.payout.api-key", "rk_test_payout_only")
          .overrideRuntimeConfigKey("paymos.payout.api-secret", "sk_test_payout_only")
          .overrideRuntimeConfigKey(
              "paymos.base-url", "http://127.0.0.1:" + SERVER.getAddress().getPort())
          .overrideRuntimeConfigKey("paymos.health.check-connectivity", "true")
          .overrideRuntimeConfigKey("paymos.health.connectivity-timeout", "2s");

  @Inject @Readiness @Any Instance<HealthCheck> readinessChecks;

  @AfterAll
  static void stopServer() {
    SERVER.stop(0);
  }

  @Test
  void payoutOnlyServicePassesLiveReadinessConnectivityCheck() {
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
    assertEquals(true, data.get("payoutConfigured"));
    assertEquals(true, data.get("connectivityCheck"));
    assertEquals(FIXED_TIME, data.get("serverTime"));
  }

  private static HttpServer startServer() {
    try {
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext(
          "/v1/time",
          exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            int status = auth != null && auth.startsWith("HMAC-SHA256 rk_test_payout_only:") ? 200 : 401;
            byte[] bytes =
                (status == 200
                        ? "{\"server_time\":" + FIXED_TIME + "}"
                        : "{\"type\":\"about:blank\",\"title\":\"Unauthorized\",\"status\":401,\"detail\":\"bad key\",\"code\":\"invalid_credentials\"}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
          });
      server.start();
      return server;
    } catch (IOException error) {
      throw new IllegalStateException(error);
    }
  }
}
