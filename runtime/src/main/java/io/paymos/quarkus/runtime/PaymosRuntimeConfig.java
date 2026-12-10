package io.paymos.quarkus.runtime;

import io.quarkus.runtime.annotations.ConfigPhase;
import io.quarkus.runtime.annotations.ConfigRoot;
import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import java.time.Duration;
import java.util.Optional;

/** Runtime configuration for the Paymos Quarkus extension. */
@ConfigMapping(prefix = "paymos")
@ConfigRoot(phase = ConfigPhase.RUN_TIME)
public interface PaymosRuntimeConfig {

  /** Payment-scoped Paymos API key ({@code pk_live_*} or {@code pk_test_*}). */
  Optional<String> apiKey();

  /** Payment-scoped Paymos API secret ({@code sk_live_*} or {@code sk_test_*}). */
  Optional<String> apiSecret();

  /**
   * Paymos Merchant API origin. Both Sandbox and Production credentials authenticate against {@code
   * https://api.paymos.io}. Plain HTTP is permitted only for loopback hosts ({@code localhost},
   * {@code 127.0.0.1}, {@code [::1]}).
   */
  @WithDefault("https://api.paymos.io")
  String baseUrl();

  /** Maximum automatic retries for safe requests and HTTP 429 responses (0 to 10). */
  @WithDefault("2")
  int maxRetries();

  /** Base exponential backoff delay between retries. Must not be negative. */
  @WithDefault("150ms")
  Duration retryBaseDelay();

  /** Per-request HTTP deadline covering both response headers and full body. Must be positive. */
  @WithDefault("30s")
  Duration timeout();

  /** Maximum accepted HTTP response body size in bytes (defaults to 10 MiB). Must be positive. */
  @WithDefault("10485760")
  int maxResponseBytes();

  /** Payout-scoped API credentials ({@code rk_live_*} / {@code rk_test_*} with {@code sk_*}). */
  PayoutConfig payout();

  /** Inbound webhook verification configuration. */
  WebhookConfig webhook();

  /** Runtime SmallRye Health check behavior. */
  HealthRuntimeConfig health();

  /** Configuration for the optional Payout-scoped {@link io.paymos.PaymosClient}. */
  interface PayoutConfig {

    /** Payout-scoped Paymos API key ({@code rk_live_*} or {@code rk_test_*}). */
    Optional<String> apiKey();

    /** Payout-scoped Paymos API secret ({@code sk_live_*} or {@code sk_test_*}). */
    Optional<String> apiSecret();
  }

  /** Configuration for inbound Paymos webhook verification. */
  interface WebhookConfig {

    /** Webhook signing secret ({@code whsec_*}). */
    Optional<String> secret();

    /** Maximum allowed clock skew and replay tolerance for webhook timestamps. */
    @WithDefault("5m")
    Duration tolerance();

    /** Maximum accepted raw webhook payload size in bytes (defaults to 1 MiB). */
    @WithDefault("1048576")
    int maxPayloadBytes();
  }

  /** Runtime behavior of the SmallRye Health readiness check. */
  interface HealthRuntimeConfig {

    /**
     * When {@code true}, the readiness health check performs a live non-retrying {@code GET
     * /v1/time} call using the configured Payment or Payout client in addition to verifying
     * configuration. Defaults to {@code false} so readiness probes verify local configuration
     * without generating outbound traffic unless explicitly enabled.
     */
    @WithDefault("false")
    boolean checkConnectivity();

    /**
     * Maximum timeout for a live readiness connectivity probe ({@code GET /v1/time}, always with 0
     * retries). Capped by {@code paymos.timeout}. Defaults to {@code 5s}.
     */
    @WithDefault("5s")
    Duration connectivityTimeout();
  }
}
