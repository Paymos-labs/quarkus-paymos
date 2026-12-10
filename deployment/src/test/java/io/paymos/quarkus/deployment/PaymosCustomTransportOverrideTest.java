package io.paymos.quarkus.deployment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.paymos.PaymosClient;
import io.paymos.ServerTime;
import io.quarkus.test.QuarkusUnitTest;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

final class PaymosCustomTransportOverrideTest {

  @RegisterExtension
  static final QuarkusUnitTest TEST =
      new QuarkusUnitTest()
          .withApplicationRoot(jar -> jar.addClass(StubTransport.class))
          .overrideRuntimeConfigKey("paymos.api-key", "pk_test_custom_transport")
          .overrideRuntimeConfigKey("paymos.api-secret", "sk_test_custom_transport");

  @Inject PaymosClient client;

  @Inject StubTransport stubTransport;

  @Test
  void customCdiTransportBeanIsUsedByProducedPaymosClient() {
    ServerTime time = client.system.time();
    assertEquals(1700000000L, time.serverTime());
    assertEquals(1, stubTransport.invocations());
    assertTrue(stubTransport.lastUri().startsWith("https://api.paymos.io/v1/time"));
  }

  @ApplicationScoped
  static class StubTransport implements PaymosClient.Transport {
    private final AtomicInteger count = new AtomicInteger();
    private volatile String lastUri;

    @Override
    public PaymosClient.Response send(
        String method, URI uri, Map<String, String> headers, byte[] body, Duration timeout) {
      count.incrementAndGet();
      lastUri = uri.toString();
      return new PaymosClient.Response(200, "{\"server_time\":1700000000}", Map.of());
    }

    int invocations() {
      return count.get();
    }

    String lastUri() {
      return lastUri;
    }
  }
}
