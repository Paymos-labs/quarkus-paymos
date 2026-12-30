package io.paymos.quarkus.runtime;

import io.paymos.PaymosException;

/**
 * Thrown when a verified Paymos webhook delivery's {@code data.is_test} environment conflicts with
 * (or is missing/non-boolean for) the configured Paymos credentials or explicit {@code
 * whsec_live_}/{@code whsec_test_} signing secret prefix.
 */
public final class PaymosWebhookEnvironmentMismatchException extends PaymosException {
  private static final long serialVersionUID = 1L;

  private static final String DEFAULT_MESSAGE =
      "Webhook event environment does not match configured Paymos credentials.";

  /** Creates an environment-mismatch exception with the static safe default message. */
  public PaymosWebhookEnvironmentMismatchException() {
    super(DEFAULT_MESSAGE);
  }

  /**
   * Creates an environment-mismatch exception with a caller-safe message (falling back to the
   * static default when {@code null} or blank).
   *
   * @param message static caller-safe error detail (must never contain secrets)
   */
  public PaymosWebhookEnvironmentMismatchException(String message) {
    super(message == null || message.isBlank() ? DEFAULT_MESSAGE : message);
  }
}
