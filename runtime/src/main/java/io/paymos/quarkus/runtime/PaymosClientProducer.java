package io.paymos.quarkus.runtime;

import io.paymos.PaymosClient;
import io.quarkus.arc.DefaultBean;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Disposes;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;

/**
 * CDI producer for the shared default {@link PaymosClient.Transport} and for Payment-scoped and
 * Payout-scoped {@link PaymosClient} beans.
 *
 * <p>Both clients and the default transport are produced as {@link Singleton} beans because {@link
 * PaymosClient} is {@code final} and cannot be proxied by a normal CDI scope. All beans are
 * annotated with {@link DefaultBean} so applications and tests can supply a custom {@link
 * PaymosClient} or {@link PaymosClient.Transport} bean (and duplicate custom transports fail fast
 * with {@code AmbiguousResolutionException}).
 */
@ApplicationScoped
public class PaymosClientProducer {

  private final PaymosRuntimeConfig config;

  /**
   * Creates the CDI producer.
   *
   * @param config Paymos runtime configuration
   */
  @Inject
  public PaymosClientProducer(PaymosRuntimeConfig config) {
    this.config = config;
  }

  /**
   * Produces the single shared default {@link PaymosClient.Transport} backed by a non-redirecting
   * {@link java.net.http.HttpClient} with bounded response sizing and daemon thread management.
   *
   * @return shared managed HTTP transport
   */
  @Produces
  @Singleton
  @DefaultBean
  public PaymosClient.Transport defaultTransport() {
    Duration timeout = PaymosConfigValidator.validateTimeout(config.timeout());
    int maxResponseBytes =
        PaymosConfigValidator.validateMaxResponseBytes(config.maxResponseBytes());
    return new PaymosHttpTransport(timeout, maxResponseBytes);
  }

  /**
   * Releases the default managed {@link PaymosHttpTransport} when the CDI container shuts down.
   *
   * @param transport default transport produced by {@link #defaultTransport()}
   */
  void closeDefaultTransport(@Disposes PaymosClient.Transport transport) {
    if (transport instanceof PaymosHttpTransport managed) {
      managed.close();
    }
  }

  /**
   * Produces the default Payment-scoped {@link PaymosClient} configured via {@code paymos.api-key}
   * and {@code paymos.api-secret}.
   *
   * @param transport resolved Paymos HTTP transport
   * @return configured Payment-scoped Paymos client
   */
  @Produces
  @Singleton
  @DefaultBean
  public PaymosClient paymentClient(PaymosClient.Transport transport) {
    return buildClient(
        config.apiKey(),
        config.apiSecret(),
        "Payment API",
        "paymos.api-key",
        "paymos.api-secret",
        transport);
  }

  /**
   * Produces the Payout-scoped {@link PaymosClient} qualified with {@link PaymosPayout}, configured
   * via {@code paymos.payout.api-key} and {@code paymos.payout.api-secret}.
   *
   * @param transport resolved Paymos HTTP transport
   * @return configured Payout-scoped Paymos client
   */
  @Produces
  @Singleton
  @PaymosPayout
  @DefaultBean
  public PaymosClient payoutClient(PaymosClient.Transport transport) {
    return buildClient(
        config.payout().apiKey(),
        config.payout().apiSecret(),
        "Payout API",
        "paymos.payout.api-key",
        "paymos.payout.api-secret",
        transport);
  }

  private PaymosClient buildClient(
      Optional<String> apiKey,
      Optional<String> apiSecret,
      String scopeLabel,
      String keyProperty,
      String secretProperty,
      PaymosClient.Transport transport) {
    PaymosConfigValidator.CredentialPair credentials =
        PaymosConfigValidator.requireCredentials(
            apiKey, apiSecret, scopeLabel, keyProperty, secretProperty);
    String baseUrl = PaymosConfigValidator.validateBaseUrl(config.baseUrl());
    int maxRetries = PaymosConfigValidator.validateMaxRetries(config.maxRetries());
    Duration retryBaseDelay =
        PaymosConfigValidator.validateRetryBaseDelay(config.retryBaseDelay());
    Duration timeout = PaymosConfigValidator.validateTimeout(config.timeout());
    return new PaymosClient(
        credentials.apiKey(),
        credentials.apiSecret(),
        baseUrl,
        transport,
        Clock.systemUTC(),
        maxRetries,
        retryBaseDelay,
        timeout);
  }
}
