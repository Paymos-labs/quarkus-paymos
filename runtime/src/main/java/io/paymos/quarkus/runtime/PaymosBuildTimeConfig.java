package io.paymos.quarkus.runtime;

import io.quarkus.runtime.annotations.ConfigPhase;
import io.quarkus.runtime.annotations.ConfigRoot;
import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

/** Build-time configuration for the Paymos Quarkus extension. */
@ConfigMapping(prefix = "paymos")
@ConfigRoot(phase = ConfigPhase.BUILD_TIME)
public interface PaymosBuildTimeConfig {

  /** SmallRye Health integration settings. */
  HealthBuildTimeConfig health();

  /** Build-time settings for SmallRye Health integration. */
  interface HealthBuildTimeConfig {

    /**
     * Whether to register the Paymos readiness health check when {@code quarkus-smallrye-health} is
     * present on the classpath.
     */
    @WithDefault("true")
    boolean enabled();
  }
}
