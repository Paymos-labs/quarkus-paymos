package io.paymos.quarkus.runtime;

import io.paymos.WebhookVerifier;
import io.quarkus.arc.DefaultBean;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.time.Duration;

/**
 * CDI producer for {@link WebhookVerifier}.
 *
 * <p>Produced as a {@link Singleton} bean because {@link WebhookVerifier} is {@code final}, and
 * annotated with {@link DefaultBean} so applications and tests can provide a custom verifier.
 */
@ApplicationScoped
public class PaymosWebhookVerifierProducer {

  private final PaymosRuntimeConfig config;

  /**
   * Creates the CDI producer.
   *
   * @param config Paymos runtime configuration
   */
  @Inject
  public PaymosWebhookVerifierProducer(PaymosRuntimeConfig config) {
    this.config = config;
  }

  /**
   * Produces the configured {@link WebhookVerifier} using {@code paymos.webhook.secret} and {@code
   * paymos.webhook.tolerance}, enforcing credential environment prefix parity against {@code
   * paymos.api-key} and {@code paymos.payout.api-key}.
   *
   * @return configured webhook verifier
   */
  @Produces
  @Singleton
  @DefaultBean
  public WebhookVerifier webhookVerifier() {
    String secret = PaymosConfigValidator.requireWebhookSecret(config.webhook().secret());
    PaymosConfigValidator.validateWebhookEnvironmentParity(config);
    Duration tolerance =
        PaymosConfigValidator.validateWebhookTolerance(config.webhook().tolerance());
    return new WebhookVerifier(secret, tolerance);
  }
}
