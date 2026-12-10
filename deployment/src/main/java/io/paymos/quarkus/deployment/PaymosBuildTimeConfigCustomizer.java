package io.paymos.quarkus.deployment;

import io.smallrye.config.SmallRyeConfigBuilder;
import io.smallrye.config.SmallRyeConfigBuilderCustomizer;
import java.util.Set;

/**
 * Allows runtime-phase {@code paymos.*} properties defined in {@code application.properties} to
 * coexist cleanly with {@link io.paymos.quarkus.runtime.PaymosBuildTimeConfig} during Quarkus
 * build-time configuration validation, while preserving strict validation for unknown keys.
 */
public final class PaymosBuildTimeConfigCustomizer implements SmallRyeConfigBuilderCustomizer {

  /** Exact set of runtime-phase configuration keys ignored during build-time validation. */
  static final Set<String> IGNORED_RUNTIME_KEYS =
      Set.of(
          "paymos.api-key",
          "paymos.api-secret",
          "paymos.base-url",
          "paymos.max-retries",
          "paymos.retry-base-delay",
          "paymos.timeout",
          "paymos.max-response-bytes",
          "paymos.payout.api-key",
          "paymos.payout.api-secret",
          "paymos.webhook.secret",
          "paymos.webhook.tolerance",
          "paymos.webhook.max-payload-bytes",
          "paymos.health.check-connectivity",
          "paymos.health.connectivity-timeout");

  /** Creates the build-time config customizer. */
  public PaymosBuildTimeConfigCustomizer() {}

  @Override
  public void configBuilder(SmallRyeConfigBuilder builder) {
    for (String key : IGNORED_RUNTIME_KEYS) {
      builder.withMappingIgnore(key);
    }
  }
}
