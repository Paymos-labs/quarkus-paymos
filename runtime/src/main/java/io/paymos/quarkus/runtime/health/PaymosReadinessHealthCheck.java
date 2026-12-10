package io.paymos.quarkus.runtime.health;

import io.paymos.PaymosApiException;
import io.paymos.PaymosClient;
import io.paymos.ServerTime;
import io.paymos.WebhookVerifier;
import io.paymos.quarkus.runtime.PaymosClientProducer;
import io.paymos.quarkus.runtime.PaymosConfigValidator;
import io.paymos.quarkus.runtime.PaymosPayout;
import io.paymos.quarkus.runtime.PaymosRuntimeConfig;
import io.paymos.quarkus.runtime.PaymosWebhookVerifierProducer;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.HealthCheckResponseBuilder;
import org.eclipse.microprofile.health.Readiness;

/**
 * Optional SmallRye Health readiness check registered automatically when {@code
 * quarkus-smallrye-health} is on the classpath and {@code paymos.health.enabled} is {@code true}.
 *
 * <p>By default ({@code paymos.health.check-connectivity=false}), verifies local configuration
 * validity, rejects partially configured credential pairs, and reports whether Payment, Payout, and
 * Webhook capabilities are configured (including custom CDI {@link PaymosClient} or {@link
 * WebhookVerifier} overrides) without making outbound HTTP calls. When {@code
 * paymos.health.check-connectivity=true}, performs a bounded, non-retrying {@code GET /v1/time}
 * probe using either the Payment or Payout credentials (or a custom CDI {@link PaymosClient}
 * override). Never includes secrets, keys, base URLs, or raw exception messages in health check
 * metadata.
 */
@Readiness
@ApplicationScoped
public class PaymosReadinessHealthCheck implements HealthCheck {

  /** Name reported on the MicroProfile Health check payload. */
  public static final String HEALTH_CHECK_NAME = "Paymos API";

  private final PaymosRuntimeConfig config;
  private final Instance<PaymosClient> paymentClientInstance;
  private final Instance<PaymosClient> payoutClientInstance;
  private final Instance<WebhookVerifier> webhookVerifierInstance;
  private final Instance<PaymosClient.Transport> transportInstance;

  /**
   * Creates the readiness health check bean.
   *
   * @param config Paymos runtime configuration
   * @param paymentClientInstance lazy CDI handle to the Payment-scoped {@link PaymosClient}
   * @param payoutClientInstance lazy CDI handle to the Payout-scoped {@link PaymosClient}
   * @param webhookVerifierInstance lazy CDI handle to the {@link WebhookVerifier}
   * @param transportInstance lazy CDI handle to the resolved {@link PaymosClient.Transport}
   */
  @Inject
  public PaymosReadinessHealthCheck(
      PaymosRuntimeConfig config,
      Instance<PaymosClient> paymentClientInstance,
      @PaymosPayout Instance<PaymosClient> payoutClientInstance,
      Instance<WebhookVerifier> webhookVerifierInstance,
      Instance<PaymosClient.Transport> transportInstance) {
    this.config = config;
    this.paymentClientInstance = paymentClientInstance;
    this.payoutClientInstance = payoutClientInstance;
    this.webhookVerifierInstance = webhookVerifierInstance;
    this.transportInstance = transportInstance;
  }

  @Override
  public HealthCheckResponse call() {
    boolean paymentKeySet = isConfigured(config.apiKey());
    boolean paymentSecretSet = isConfigured(config.apiSecret());
    boolean payoutKeySet = isConfigured(config.payout().apiKey());
    boolean payoutSecretSet = isConfigured(config.payout().apiSecret());

    boolean paymentPartial = paymentKeySet ^ paymentSecretSet;
    boolean payoutPartial = payoutKeySet ^ payoutSecretSet;

    boolean customPaymentClient = hasCustomBean(paymentClientInstance, PaymosClientProducer.class);
    boolean customPayoutClient = hasCustomBean(payoutClientInstance, PaymosClientProducer.class);
    boolean customWebhookVerifier =
        hasCustomBean(webhookVerifierInstance, PaymosWebhookVerifierProducer.class);

    boolean paymentConfigComplete = paymentKeySet && paymentSecretSet;
    boolean payoutConfigComplete = payoutKeySet && payoutSecretSet;
    boolean paymentConfigured = paymentConfigComplete || customPaymentClient;
    boolean payoutConfigured = payoutConfigComplete || customPayoutClient;
    boolean webhookConfigured = isConfigured(config.webhook().secret()) || customWebhookVerifier;
    boolean connectivityCheck = config.health().checkConnectivity();

    HealthCheckResponseBuilder builder =
        HealthCheckResponse.named(HEALTH_CHECK_NAME)
            .withData("paymentConfigured", paymentConfigured)
            .withData("payoutConfigured", payoutConfigured)
            .withData("webhookConfigured", webhookConfigured)
            .withData("connectivityCheck", connectivityCheck);

    final String baseUrl;
    final Duration timeout;
    final Duration connectivityTimeout;
    try {
      baseUrl = PaymosConfigValidator.validateBaseUrl(config.baseUrl());
      PaymosConfigValidator.validateMaxRetries(config.maxRetries());
      PaymosConfigValidator.validateRetryBaseDelay(config.retryBaseDelay());
      timeout = PaymosConfigValidator.validateTimeout(config.timeout());
      PaymosConfigValidator.validateMaxResponseBytes(config.maxResponseBytes());
      PaymosConfigValidator.validateWebhookTolerance(config.webhook().tolerance());
      PaymosConfigValidator.validateMaxPayloadBytes(config.webhook().maxPayloadBytes());
      connectivityTimeout =
          PaymosConfigValidator.validateConnectivityTimeout(config.health().connectivityTimeout());
      PaymosConfigValidator.validateOptionalCredential(config.apiKey(), "paymos.api-key");
      PaymosConfigValidator.validateOptionalCredential(config.apiSecret(), "paymos.api-secret");
      PaymosConfigValidator.validateOptionalCredential(
          config.payout().apiKey(), "paymos.payout.api-key");
      PaymosConfigValidator.validateOptionalCredential(
          config.payout().apiSecret(), "paymos.payout.api-secret");
      PaymosConfigValidator.validateOptionalCredential(
          config.webhook().secret(), "paymos.webhook.secret");
    } catch (IllegalArgumentException invalidConfig) {
      return builder.down().withData("reason", "invalid_configuration").build();
    }

    if (paymentPartial || payoutPartial) {
      return builder.down().withData("reason", "incomplete_credentials").build();
    }

    if (!paymentConfigured && !payoutConfigured && !webhookConfigured) {
      return builder.down().withData("reason", "not_configured").build();
    }

    if (!connectivityCheck) {
      return builder.up().build();
    }

    if (!paymentConfigured && !payoutConfigured) {
      return builder
          .down()
          .withData("reason", "api_credentials_required_for_connectivity_check")
          .build();
    }

    Duration probeTimeout =
        connectivityTimeout.compareTo(timeout) < 0 ? connectivityTimeout : timeout;

    try {
      ServerTime serverTime;
      if (customPaymentClient) {
        serverTime = probeManagedClient(paymentClientInstance);
      } else if (paymentConfigComplete) {
        serverTime =
            probeWithCredentials(
                config.apiKey().orElseThrow(),
                config.apiSecret().orElseThrow(),
                baseUrl,
                probeTimeout);
      } else if (customPayoutClient) {
        serverTime = probeManagedClient(payoutClientInstance);
      } else {
        serverTime =
            probeWithCredentials(
                config.payout().apiKey().orElseThrow(),
                config.payout().apiSecret().orElseThrow(),
                baseUrl,
                probeTimeout);
      }
      return builder.up().withData("serverTime", serverTime.serverTime()).build();
    } catch (PaymosApiException apiError) {
      return builder
          .down()
          .withData("reason", "api_error")
          .withData("status", apiError.statusCode())
          .withData("kind", apiError.kind())
          .build();
    } catch (RuntimeException connectivityError) {
      return builder.down().withData("reason", "connectivity_failed").build();
    }
  }

  private ServerTime probeManagedClient(Instance<PaymosClient> clientInstance) {
    Instance.Handle<PaymosClient> handle = clientInstance.getHandle();
    try {
      return handle.get().system.time();
    } finally {
      if (handle != null
          && handle.getBean() != null
          && Dependent.class.equals(handle.getBean().getScope())) {
        handle.destroy();
      }
    }
  }

  private ServerTime probeWithCredentials(
      String apiKey, String apiSecret, String baseUrl, Duration probeTimeout) {
    Instance.Handle<PaymosClient.Transport> transportHandle = transportInstance.getHandle();
    try {
      PaymosClient probeClient =
          new PaymosClient(
              apiKey,
              apiSecret,
              baseUrl,
              transportHandle.get(),
              Clock.systemUTC(),
              0,
              Duration.ZERO,
              probeTimeout);
      return probeClient.system.time();
    } finally {
      if (transportHandle != null
          && transportHandle.getBean() != null
          && Dependent.class.equals(transportHandle.getBean().getScope())) {
        transportHandle.destroy();
      }
    }
  }

  private static boolean hasCustomBean(Instance<?> instance, Class<?> defaultProducerClass) {
    if (instance.isUnsatisfied() || instance.isAmbiguous()) {
      return false;
    }
    Instance.Handle<?> handle = instance.getHandle();
    return handle != null
        && handle.getBean() != null
        && !defaultProducerClass.equals(handle.getBean().getBeanClass());
  }

  private static boolean isConfigured(Optional<String> value) {
    return value != null && value.isPresent() && !value.get().isBlank();
  }
}
