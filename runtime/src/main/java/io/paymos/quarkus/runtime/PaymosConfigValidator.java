package io.paymos.quarkus.runtime;

import java.net.URI;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;

/**
 * Validates Paymos Quarkus configuration values without leaking secrets or sensitive values in
 * exception messages.
 */
public final class PaymosConfigValidator {

  private static final int MIN_RETRIES = 0;
  private static final int MAX_RETRIES = 10;
  private static final int MIN_PORT = 1;
  private static final int MAX_PORT = 65535;

  private PaymosConfigValidator() {}

  /**
   * Validates that both an API key and API secret are configured, non-blank, and free of ASCII
   * control characters.
   *
   * @param key optional API key
   * @param secret optional API secret
   * @param scopeLabel human-readable credential scope (e.g. "Payment API" or "Payout API")
   * @param keyProperty configuration property name for the API key
   * @param secretProperty configuration property name for the API secret
   * @return validated non-blank key/secret pair
   * @throws IllegalStateException if either credential is missing or blank
   * @throws IllegalArgumentException if either credential contains ASCII control characters
   */
  public static CredentialPair requireCredentials(
      Optional<String> key,
      Optional<String> secret,
      String scopeLabel,
      String keyProperty,
      String secretProperty) {
    String resolvedKey = key == null ? null : key.orElse(null);
    String resolvedSecret = secret == null ? null : secret.orElse(null);
    if (resolvedKey == null
        || resolvedKey.isBlank()
        || resolvedSecret == null
        || resolvedSecret.isBlank()) {
      throw new IllegalStateException(
          "Paymos "
              + scopeLabel
              + " credentials ("
              + keyProperty
              + " and "
              + secretProperty
              + ") are not configured");
    }
    validateNoControlCharacters(resolvedKey, keyProperty);
    validateNoControlCharacters(resolvedSecret, secretProperty);
    return new CredentialPair(resolvedKey, resolvedSecret);
  }

  /**
   * Validates that the webhook signing secret is configured, non-blank, and free of ASCII control
   * characters.
   *
   * @param secret optional webhook signing secret
   * @return non-blank webhook signing secret
   * @throws IllegalStateException if missing or blank
   * @throws IllegalArgumentException if the secret contains ASCII control characters
   */
  public static String requireWebhookSecret(Optional<String> secret) {
    String resolved = secret == null ? null : secret.orElse(null);
    if (resolved == null || resolved.isBlank()) {
      throw new IllegalStateException(
          "Paymos webhook signing secret (paymos.webhook.secret) is not configured");
    }
    validateNoControlCharacters(resolved, "paymos.webhook.secret");
    return resolved;
  }

  /**
   * Validates an optional credential value if present and non-blank, rejecting ASCII control
   * characters without echoing the value.
   *
   * @param value optional credential value
   * @param propertyName property name reported in any validation failure
   * @throws IllegalArgumentException if present and containing control characters
   */
  public static void validateOptionalCredential(Optional<String> value, String propertyName) {
    if (value != null && value.isPresent() && !value.get().isBlank()) {
      validateNoControlCharacters(value.get(), propertyName);
    }
  }

  /**
   * Rejects ASCII control characters ({@code <= 0x1F} or {@code 0x7F}, including {@code \r} and
   * {@code \n}) in credential values without echoing the value.
   *
   * @param value credential string to check
   * @param propertyName property name reported on failure
   * @throws IllegalArgumentException if any control character is found
   */
  public static void validateNoControlCharacters(String value, String propertyName) {
    if (value == null) {
      throw new IllegalArgumentException(propertyName + " is required");
    }
    for (int i = 0; i < value.length(); i++) {
      char ch = value.charAt(i);
      if (ch <= 0x1F || ch == 0x7F) {
        throw new IllegalArgumentException(propertyName + " must not contain control characters");
      }
    }
  }

  /**
   * Validates and normalizes the configured Paymos API base URL.
   *
   * <p>Enforces HTTPS for all non-loopback hosts, rejects embedded userinfo, invalid or empty
   * ports, paths, query strings, and fragments, and strips trailing slashes.
   *
   * @param baseUrl configured base URL
   * @return normalized origin without trailing slashes
   * @throws IllegalArgumentException if the URL violates origin or transport security rules
   */
  public static String validateBaseUrl(String baseUrl) {
    if (baseUrl == null || baseUrl.isBlank()) {
      throw new IllegalArgumentException("paymos.base-url must not be blank");
    }
    String stripped = baseUrl.strip();
    final URI parsed;
    try {
      parsed = URI.create(stripped);
    } catch (IllegalArgumentException error) {
      throw new IllegalArgumentException("paymos.base-url must be a valid absolute origin");
    }
    if (parsed.getRawUserInfo() != null) {
      throw new IllegalArgumentException("paymos.base-url must not contain user info");
    }
    String rawPath = parsed.getRawPath();
    if (!parsed.isAbsolute()
        || parsed.getHost() == null
        || parsed.getHost().isEmpty()
        || parsed.getRawQuery() != null
        || parsed.getRawFragment() != null
        || (rawPath != null && !rawPath.isEmpty() && !rawPath.equals("/"))) {
      throw new IllegalArgumentException(
          "paymos.base-url must be an absolute origin without a path, query, or fragment");
    }
    validatePort(parsed);

    String scheme =
        parsed.getScheme() == null ? "" : parsed.getScheme().toLowerCase(Locale.ROOT);
    String host = parsed.getHost().toLowerCase(Locale.ROOT);
    boolean loopback =
        host.equals("localhost") || host.equals("127.0.0.1") || host.equals("[::1]");
    if (!scheme.equals("https") && !(scheme.equals("http") && loopback)) {
      throw new IllegalArgumentException(
          "paymos.base-url must use HTTPS (plain HTTP is allowed only for loopback hosts)");
    }
    return stripped.replaceAll("/+$", "");
  }

  private static void validatePort(URI parsed) {
    String rawAuthority = parsed.getRawAuthority();
    if (rawAuthority != null) {
      int colonIndex;
      if (rawAuthority.startsWith("[")) {
        int closingBracket = rawAuthority.indexOf(']');
        if (closingBracket < 0) {
          throw new IllegalArgumentException("paymos.base-url must be a valid absolute origin");
        }
        colonIndex =
            closingBracket + 1 < rawAuthority.length() && rawAuthority.charAt(closingBracket + 1) == ':'
                ? closingBracket + 1
                : -1;
      } else {
        colonIndex = rawAuthority.lastIndexOf(':');
      }
      if (colonIndex >= 0) {
        String portSegment = rawAuthority.substring(colonIndex + 1);
        if (portSegment.isEmpty()) {
          throw new IllegalArgumentException("paymos.base-url must not contain an empty port");
        }
        final int port;
        try {
          port = Integer.parseInt(portSegment);
        } catch (NumberFormatException error) {
          throw new IllegalArgumentException(
              "paymos.base-url port must be between " + MIN_PORT + " and " + MAX_PORT);
        }
        if (port < MIN_PORT || port > MAX_PORT) {
          throw new IllegalArgumentException(
              "paymos.base-url port must be between " + MIN_PORT + " and " + MAX_PORT);
        }
      }
    }
    int parsedPort = parsed.getPort();
    if (parsedPort != -1 && (parsedPort < MIN_PORT || parsedPort > MAX_PORT)) {
      throw new IllegalArgumentException(
          "paymos.base-url port must be between " + MIN_PORT + " and " + MAX_PORT);
    }
  }

  /**
   * Validates the maximum retry count.
   *
   * @param maxRetries retry count
   * @return validated retry count
   * @throws IllegalArgumentException if outside 0..10
   */
  public static int validateMaxRetries(int maxRetries) {
    if (maxRetries < MIN_RETRIES || maxRetries > MAX_RETRIES) {
      throw new IllegalArgumentException(
          "paymos.max-retries must be between " + MIN_RETRIES + " and " + MAX_RETRIES);
    }
    return maxRetries;
  }

  /**
   * Validates the base retry backoff delay.
   *
   * @param retryBaseDelay configured base delay
   * @return validated duration
   * @throws IllegalArgumentException if null or negative
   */
  public static Duration validateRetryBaseDelay(Duration retryBaseDelay) {
    if (retryBaseDelay == null || retryBaseDelay.isNegative()) {
      throw new IllegalArgumentException("paymos.retry-base-delay must not be negative");
    }
    return retryBaseDelay;
  }

  /**
   * Validates the per-request HTTP timeout.
   *
   * @param timeout configured timeout
   * @return validated duration
   * @throws IllegalArgumentException if null, zero, or negative
   */
  public static Duration validateTimeout(Duration timeout) {
    if (timeout == null || timeout.isNegative() || timeout.isZero()) {
      throw new IllegalArgumentException("paymos.timeout must be positive");
    }
    return timeout;
  }

  /**
   * Validates the maximum HTTP response body size in bytes.
   *
   * @param maxResponseBytes configured maximum byte count
   * @return validated byte limit
   * @throws IllegalArgumentException if not positive
   */
  public static int validateMaxResponseBytes(int maxResponseBytes) {
    if (maxResponseBytes <= 0) {
      throw new IllegalArgumentException("paymos.max-response-bytes must be positive");
    }
    return maxResponseBytes;
  }

  /**
   * Validates the live readiness connectivity probe timeout.
   *
   * @param connectivityTimeout configured readiness probe timeout
   * @return validated duration
   * @throws IllegalArgumentException if null, zero, or negative
   */
  public static Duration validateConnectivityTimeout(Duration connectivityTimeout) {
    if (connectivityTimeout == null
        || connectivityTimeout.isNegative()
        || connectivityTimeout.isZero()) {
      throw new IllegalArgumentException("paymos.health.connectivity-timeout must be positive");
    }
    return connectivityTimeout;
  }

  /**
   * Validates the webhook replay tolerance window.
   *
   * @param tolerance configured tolerance
   * @return validated duration
   * @throws IllegalArgumentException if null or negative
   */
  public static Duration validateWebhookTolerance(Duration tolerance) {
    if (tolerance == null || tolerance.isNegative()) {
      throw new IllegalArgumentException("paymos.webhook.tolerance must not be negative");
    }
    return tolerance;
  }

  /**
   * Validates the maximum webhook payload size in bytes.
   *
   * @param maxPayloadBytes configured maximum byte count
   * @return validated byte limit
   * @throws IllegalArgumentException if not positive
   */
  public static int validateMaxPayloadBytes(int maxPayloadBytes) {
    if (maxPayloadBytes <= 0) {
      throw new IllegalArgumentException("paymos.webhook.max-payload-bytes must be positive");
    }
    return maxPayloadBytes;
  }

  /**
   * Infers the expected webhook {@code data.is_test} environment from a Payment ({@code pk_*}) or
   * Payout ({@code rk_*}) API key prefix.
   *
   * @param apiKey optional Paymos API key
   * @return {@code Optional.of(false)} for {@code pk_live_*}/{@code rk_live_*}, {@code
   *     Optional.of(true)} for {@code pk_test_*}/{@code rk_test_*}, or {@code Optional.empty()}
   */
  public static Optional<Boolean> inferApiKeyIsTest(Optional<String> apiKey) {
    if (apiKey == null || apiKey.isEmpty()) {
      return Optional.empty();
    }
    return inferApiKeyIsTest(apiKey.get());
  }

  /**
   * Infers the expected webhook {@code data.is_test} environment from a Payment ({@code pk_*}) or
   * Payout ({@code rk_*}) API key prefix.
   *
   * @param apiKey Paymos API key value
   * @return {@code Optional.of(false)} for {@code pk_live_*}/{@code rk_live_*}, {@code
   *     Optional.of(true)} for {@code pk_test_*}/{@code rk_test_*}, or {@code Optional.empty()}
   */
  public static Optional<Boolean> inferApiKeyIsTest(String apiKey) {
    if (apiKey == null || apiKey.isBlank()) {
      return Optional.empty();
    }
    if (apiKey.startsWith("pk_live_") || apiKey.startsWith("rk_live_")) {
      return Optional.of(Boolean.FALSE);
    }
    if (apiKey.startsWith("pk_test_") || apiKey.startsWith("rk_test_")) {
      return Optional.of(Boolean.TRUE);
    }
    return Optional.empty();
  }

  /**
   * Infers the expected webhook {@code data.is_test} environment from an explicit webhook signing
   * secret prefix ({@code whsec_live_*} or {@code whsec_test_*}). Generic unprefixed {@code
   * whsec_*} secrets return {@code Optional.empty()}.
   *
   * @param webhookSecret optional Paymos webhook signing secret
   * @return {@code Optional.of(false)} for {@code whsec_live_*}, {@code Optional.of(true)} for
   *     {@code whsec_test_*}, or {@code Optional.empty()} for generic {@code whsec_*} or absent
   */
  public static Optional<Boolean> inferWebhookSecretIsTest(Optional<String> webhookSecret) {
    if (webhookSecret == null || webhookSecret.isEmpty()) {
      return Optional.empty();
    }
    return inferWebhookSecretIsTest(webhookSecret.get());
  }

  /**
   * Infers the expected webhook {@code data.is_test} environment from an explicit webhook signing
   * secret prefix ({@code whsec_live_*} or {@code whsec_test_*}). Generic unprefixed {@code
   * whsec_*} secrets return {@code Optional.empty()}.
   *
   * @param webhookSecret Paymos webhook signing secret
   * @return {@code Optional.of(false)} for {@code whsec_live_*}, {@code Optional.of(true)} for
   *     {@code whsec_test_*}, or {@code Optional.empty()} for generic {@code whsec_*} or blank
   */
  public static Optional<Boolean> inferWebhookSecretIsTest(String webhookSecret) {
    if (webhookSecret == null || webhookSecret.isBlank()) {
      return Optional.empty();
    }
    if (webhookSecret.startsWith("whsec_live_")) {
      return Optional.of(Boolean.FALSE);
    }
    if (webhookSecret.startsWith("whsec_test_")) {
      return Optional.of(Boolean.TRUE);
    }
    return Optional.empty();
  }

  /**
   * Validates environment prefix parity across configured Payment API key ({@code paymos.api-key}),
   * Payout API key ({@code paymos.payout.api-key}), primary webhook secret ({@code
   * paymos.webhook.secret}), and optional rotated previous webhook secret ({@code
   * paymos.webhook.previous-secret}), returning the resolved expected {@code data.is_test}
   * environment without ever echoing credential values.
   *
   * @param paymentApiKey optional {@code paymos.api-key}
   * @param payoutApiKey optional {@code paymos.payout.api-key}
   * @param webhookSecret optional {@code paymos.webhook.secret}
   * @param previousWebhookSecret optional {@code paymos.webhook.previous-secret}
   * @return {@code Optional.of(false)} for Live, {@code Optional.of(true)} for Sandbox, or {@code
   *     Optional.empty()} when webhook-only with generic unprefixed {@code whsec_*} secret(s)
   * @throws IllegalArgumentException if any two configured credentials disagree on environment
   */
  public static Optional<Boolean> resolveExpectedWebhookIsTest(
      Optional<String> paymentApiKey,
      Optional<String> payoutApiKey,
      Optional<String> webhookSecret,
      Optional<String> previousWebhookSecret) {
    Optional<Boolean> paymentIsTest = inferApiKeyIsTest(paymentApiKey);
    Optional<Boolean> payoutIsTest = inferApiKeyIsTest(payoutApiKey);
    Optional<Boolean> secretIsTest = inferWebhookSecretIsTest(webhookSecret);
    Optional<Boolean> previousSecretIsTest = inferWebhookSecretIsTest(previousWebhookSecret);

    if (paymentIsTest.isPresent()
        && payoutIsTest.isPresent()
        && !paymentIsTest.equals(payoutIsTest)) {
      throw new IllegalArgumentException(
          "paymos.api-key and paymos.payout.api-key must target the same environment");
    }

    Optional<Boolean> apiIsTest = paymentIsTest.isPresent() ? paymentIsTest : payoutIsTest;

    if (apiIsTest.isPresent()
        && secretIsTest.isPresent()
        && !apiIsTest.equals(secretIsTest)) {
      throw new IllegalArgumentException(
          "paymos.webhook.secret environment prefix must match configured Paymos API key"
              + " environment");
    }

    if (apiIsTest.isPresent()
        && previousSecretIsTest.isPresent()
        && !apiIsTest.equals(previousSecretIsTest)) {
      throw new IllegalArgumentException(
          "paymos.webhook.previous-secret environment prefix must match configured Paymos API key"
              + " environment");
    }

    if (secretIsTest.isPresent()
        && previousSecretIsTest.isPresent()
        && !secretIsTest.equals(previousSecretIsTest)) {
      throw new IllegalArgumentException(
          "paymos.webhook.previous-secret environment prefix must match paymos.webhook.secret"
              + " environment");
    }

    if (apiIsTest.isPresent()) {
      return apiIsTest;
    }
    if (secretIsTest.isPresent()) {
      return secretIsTest;
    }
    return previousSecretIsTest;
  }

  /**
   * Validates environment prefix parity across configured Payment API key, Payout API key, and
   * primary webhook secret, returning the resolved expected {@code data.is_test} environment.
   *
   * @param paymentApiKey optional {@code paymos.api-key}
   * @param payoutApiKey optional {@code paymos.payout.api-key}
   * @param webhookSecret optional {@code paymos.webhook.secret}
   * @return resolved expected {@code data.is_test} environment, or {@code Optional.empty()}
   * @throws IllegalArgumentException if any two configured credentials disagree on environment
   */
  public static Optional<Boolean> resolveExpectedWebhookIsTest(
      Optional<String> paymentApiKey,
      Optional<String> payoutApiKey,
      Optional<String> webhookSecret) {
    return resolveExpectedWebhookIsTest(
        paymentApiKey, payoutApiKey, webhookSecret, Optional.empty());
  }

  /**
   * Validates environment prefix parity across the given {@link PaymosRuntimeConfig} and resolves
   * the expected webhook {@code data.is_test} environment.
   *
   * @param config Paymos runtime configuration
   * @return resolved expected {@code data.is_test} environment, or {@code Optional.empty()}
   * @throws IllegalArgumentException if configured credentials disagree on environment
   */
  public static Optional<Boolean> resolveExpectedWebhookIsTest(PaymosRuntimeConfig config) {
    if (config == null) {
      return Optional.empty();
    }
    Optional<String> payoutKey =
        config.payout() == null ? Optional.empty() : config.payout().apiKey();
    Optional<String> webhookSecret =
        config.webhook() == null ? Optional.empty() : config.webhook().secret();
    return resolveExpectedWebhookIsTest(
        config.apiKey(), payoutKey, webhookSecret, Optional.empty());
  }

  /**
   * Enforces environment prefix parity across configured Paymos API keys and webhook signing
   * secrets.
   *
   * @param paymentApiKey optional {@code paymos.api-key}
   * @param payoutApiKey optional {@code paymos.payout.api-key}
   * @param webhookSecret optional {@code paymos.webhook.secret}
   * @param previousWebhookSecret optional {@code paymos.webhook.previous-secret}
   * @throws IllegalArgumentException if any two configured credentials disagree on environment
   */
  public static void validateWebhookEnvironmentParity(
      Optional<String> paymentApiKey,
      Optional<String> payoutApiKey,
      Optional<String> webhookSecret,
      Optional<String> previousWebhookSecret) {
    resolveExpectedWebhookIsTest(
        paymentApiKey, payoutApiKey, webhookSecret, previousWebhookSecret);
  }

  /**
   * Enforces environment prefix parity across the given {@link PaymosRuntimeConfig}.
   *
   * @param config Paymos runtime configuration
   * @throws IllegalArgumentException if configured credentials disagree on environment
   */
  public static void validateWebhookEnvironmentParity(PaymosRuntimeConfig config) {
    resolveExpectedWebhookIsTest(config);
  }

  /** Validated non-blank API key and secret pair. */
  public record CredentialPair(String apiKey, String apiSecret) {
    @Override
    public String toString() {
      return "CredentialPair[redacted]";
    }
  }
}
