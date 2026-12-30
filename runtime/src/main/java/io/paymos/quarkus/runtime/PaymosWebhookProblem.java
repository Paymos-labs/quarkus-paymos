package io.paymos.quarkus.runtime;

import io.paymos.PaymosApiException;
import io.paymos.PaymosException;
import io.paymos.WebhookSignatureException;
import io.paymos.WebhookTimestampException;

/**
 * Static, safe RFC 9457 Problem Details payload for rejected Paymos webhook deliveries.
 *
 * <p>Intended exclusively for exceptions thrown by webhook verification and payload parsing ({@link
 * PaymosWebhookHelper#verifyAndParse} and {@link PaymosWebhookHelper#convertData}). Do not wrap
 * downstream database or upstream Paymos API calls in the same {@code try/catch} block.
 *
 * <p>Never echoes raw secrets, configuration values, headers, request bodies, or internal stack
 * details. Unexpected verification failures (such as a missing webhook secret configuration) are
 * masked fail-closed as HTTP 401 {@code invalid_signature}.
 *
 * @param type canonical Paymos error documentation URI
 * @param title short HTTP status title
 * @param status HTTP status code
 * @param detail static safe human-readable explanation
 * @param code stable Paymos error code
 */
public record PaymosWebhookProblem(
    String type, String title, int status, String detail, String code) {

  /** Canonical RFC 9457 media type with UTF-8 charset. */
  public static final String CONTENT_TYPE = "application/problem+json; charset=utf-8";

  private static final PaymosWebhookProblem INVALID_SIGNATURE =
      new PaymosWebhookProblem(
          "https://paymos.io/docs/errors/codes#invalid_signature",
          "Unauthorized",
          401,
          "Webhook signature verification failed.",
          "invalid_signature");

  private static final PaymosWebhookProblem TIMESTAMP_EXPIRED =
      new PaymosWebhookProblem(
          "https://paymos.io/docs/errors/codes#webhook_timestamp_expired",
          "Unauthorized",
          401,
          "Webhook timestamp is outside the allowed replay window.",
          "webhook_timestamp_expired");

  private static final PaymosWebhookProblem PAYLOAD_TOO_LARGE =
      new PaymosWebhookProblem(
          "https://paymos.io/docs/errors/codes#payload_too_large",
          "Payload Too Large",
          413,
          "Webhook payload exceeds the maximum allowed size.",
          "payload_too_large");

  private static final PaymosWebhookProblem ENVIRONMENT_MISMATCH =
      new PaymosWebhookProblem(
          "https://paymos.io/docs/errors/codes#environment_mismatch",
          "Forbidden",
          403,
          "Webhook event environment does not match configured Paymos credentials.",
          "environment_mismatch");

  private static final PaymosWebhookProblem INVALID_PAYLOAD =
      new PaymosWebhookProblem(
          "https://paymos.io/docs/errors/codes#invalid_payload",
          "Bad Request",
          400,
          "Webhook payload is invalid.",
          "invalid_payload");

  /**
   * Maps a webhook verification or parsing exception to a static RFC 9457 Problem Details record
   * without leaking secrets or internal failure details.
   *
   * <p>{@link PaymosApiException} is explicitly excluded from the {@code 400 invalid_payload}
   * branch so upstream Merchant API errors are never misclassified as malformed webhook bodies.
   *
   * @param error verification or parsing failure
   * @return safe Problem Details payload
   */
  public static PaymosWebhookProblem fromException(Throwable error) {
    if (error instanceof PaymosWebhookPayloadTooLargeException) {
      return PAYLOAD_TOO_LARGE;
    }
    if (error instanceof PaymosWebhookEnvironmentMismatchException) {
      return ENVIRONMENT_MISMATCH;
    }
    if (error instanceof WebhookTimestampException) {
      return TIMESTAMP_EXPIRED;
    }
    if (error instanceof WebhookSignatureException) {
      return INVALID_SIGNATURE;
    }
    if (error instanceof PaymosException && !(error instanceof PaymosApiException)) {
      return INVALID_PAYLOAD;
    }
    return INVALID_SIGNATURE;
  }
}
