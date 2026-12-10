package io.paymos.quarkus.runtime;

import io.paymos.PaymosException;

/**
 * Thrown when an inbound webhook payload exceeds the configured {@code
 * paymos.webhook.max-payload-bytes} safety limit.
 */
public final class PaymosWebhookPayloadTooLargeException extends PaymosException {
  private static final long serialVersionUID = 1L;

  private final int maxPayloadBytes;
  private final int actualBytes;

  /**
   * Creates an oversized-payload exception.
   *
   * @param maxPayloadBytes configured byte limit
   * @param actualBytes observed raw body size in bytes
   */
  public PaymosWebhookPayloadTooLargeException(int maxPayloadBytes, int actualBytes) {
    super(
        "Webhook payload size ("
            + actualBytes
            + " bytes) exceeds maximum allowed size ("
            + maxPayloadBytes
            + " bytes)");
    this.maxPayloadBytes = maxPayloadBytes;
    this.actualBytes = actualBytes;
  }

  /** Returns the configured maximum payload size in bytes. */
  public int maxPayloadBytes() {
    return maxPayloadBytes;
  }

  /** Returns the observed payload size in bytes. */
  public int actualBytes() {
    return actualBytes;
  }
}
