package io.paymos.quarkus.runtime;

import io.quarkus.runtime.configuration.ConfigBuilder;
import io.smallrye.config.SmallRyeConfigBuilder;

/**
 * Registers the build-time {@code paymos.health.enabled} property as ignored during runtime mapping
 * validation while preserving strict unknown-property validation for all other {@code paymos.*}
 * properties.
 */
public final class PaymosRuntimeConfigBuilder implements ConfigBuilder {

  /** Creates the runtime config builder. */
  public PaymosRuntimeConfigBuilder() {}

  @Override
  public SmallRyeConfigBuilder configBuilder(SmallRyeConfigBuilder builder) {
    return builder.withMappingIgnore("paymos.health.enabled");
  }
}
