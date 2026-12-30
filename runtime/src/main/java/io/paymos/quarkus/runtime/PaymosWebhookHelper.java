package io.paymos.quarkus.runtime;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import io.paymos.PaymosException;
import io.paymos.WebhookEvent;
import io.paymos.WebhookSignatureException;
import io.paymos.WebhookVerifier;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

/**
 * Convenience CDI bean for verifying and parsing raw Paymos webhook deliveries in Quarkus endpoints
 * with bounded payload size protection and safe RFC 9457 Problem Details error mapping.
 *
 * <p>Always pass the exact raw request bytes received on the wire (never re-serialized JSON) and
 * the {@link #SIGNATURE_HEADER} ({@code X-Webhook-Signature}) header value.
 */
@ApplicationScoped
public class PaymosWebhookHelper {

  /** Canonical HTTP header carrying the timestamped Paymos HMAC-SHA256 webhook signature. */
  public static final String SIGNATURE_HEADER = "X-Webhook-Signature";

  private static final ObjectMapper EVENT_DATA_MAPPER =
      new ObjectMapper()
          .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
          .setDefaultPropertyInclusion(JsonInclude.Include.NON_NULL)
          .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
          .configure(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, true);

  private final PaymosRuntimeConfig config;
  private final Instance<WebhookVerifier> verifierInstance;

  /**
   * Creates the webhook helper bean.
   *
   * @param config Paymos runtime configuration
   * @param verifierInstance lazy CDI handle to the configured {@link WebhookVerifier}
   */
  @Inject
  public PaymosWebhookHelper(
      PaymosRuntimeConfig config, Instance<WebhookVerifier> verifierInstance) {
    this.config = config;
    this.verifierInstance = verifierInstance;
  }

  /**
   * Verifies a raw webhook payload against the current UTC instant, failing closed on any missing
   * configuration, oversized payload, invalid header, stale timestamp, or signature mismatch.
   *
   * @param signatureHeader value of the {@code X-Webhook-Signature} header
   * @param rawBody exact raw request body bytes
   * @return {@code true} only if size, timestamp, and HMAC-SHA256 signature are all valid
   */
  public boolean verify(String signatureHeader, byte[] rawBody) {
    return verify(signatureHeader, rawBody, Instant.now());
  }

  /**
   * Verifies a raw webhook payload against an explicit timestamp, failing closed on any error.
   *
   * @param signatureHeader value of the {@code X-Webhook-Signature} header
   * @param rawBody exact raw request body bytes
   * @param now reference instant for replay-window validation
   * @return {@code true} only if size, timestamp, and HMAC-SHA256 signature are all valid
   */
  public boolean verify(String signatureHeader, byte[] rawBody, Instant now) {
    if (rawBody == null || now == null) {
      return false;
    }
    try {
      int maxBytes =
          PaymosConfigValidator.validateMaxPayloadBytes(config.webhook().maxPayloadBytes());
      if (rawBody.length > maxBytes) {
        return false;
      }
      if (verifierInstance.isUnsatisfied()) {
        return false;
      }
      Optional<Boolean> expectedIsTest =
          PaymosConfigValidator.resolveExpectedWebhookIsTest(config);
      if (expectedIsTest.isEmpty()) {
        return withVerifier(verifier -> verifier.verify(signatureHeader, rawBody, now));
      }
      WebhookEvent<JsonNode> jsonEvent =
          withVerifier(
              verifier -> verifier.constructEvent(signatureHeader, rawBody, now, JsonNode.class));
      enforceWebhookEnvironmentParity(jsonEvent, expectedIsTest);
      return true;
    } catch (RuntimeException ignored) {
      return false;
    }
  }

  /**
   * Verifies and parses a webhook delivery into a {@link JsonNode} event using the current UTC
   * instant.
   *
   * @param signatureHeader value of the {@code X-Webhook-Signature} header
   * @param rawBody exact raw request body bytes
   * @return verified webhook event envelope
   * @throws PaymosWebhookPayloadTooLargeException if the raw payload exceeds {@code
   *     paymos.webhook.max-payload-bytes}
   * @throws PaymosWebhookEnvironmentMismatchException if {@code data.is_test} is missing,
   *     non-boolean, or does not match the configured credential/secret environment
   * @throws io.paymos.WebhookSignatureException if the signature header is missing, malformed, or
   *     invalid
   * @throws io.paymos.WebhookTimestampException if the timestamp is outside the replay tolerance
   * @throws PaymosException if the JSON body or event envelope is invalid
   */
  public WebhookEvent<JsonNode> verifyAndParse(String signatureHeader, byte[] rawBody) {
    return verifyAndParse(signatureHeader, rawBody, Instant.now(), JsonNode.class);
  }

  /**
   * Verifies and parses a webhook delivery into a {@link JsonNode} event using an explicit
   * reference instant.
   *
   * @param signatureHeader value of the {@code X-Webhook-Signature} header
   * @param rawBody exact raw request body bytes
   * @param now reference instant for replay-window validation
   * @return verified webhook event envelope
   */
  public WebhookEvent<JsonNode> verifyAndParse(
      String signatureHeader, byte[] rawBody, Instant now) {
    return verifyAndParse(signatureHeader, rawBody, now, JsonNode.class);
  }

  /**
   * Verifies and parses a webhook delivery into a typed {@code data} payload (for example {@link
   * io.paymos.PaymentChannelDeposit}) using the current UTC instant.
   *
   * @param <T> target data payload type
   * @param signatureHeader value of the {@code X-Webhook-Signature} header
   * @param rawBody exact raw request body bytes
   * @param dataType class to deserialize the {@code data} object into
   * @return verified typed webhook event envelope
   */
  public <T> WebhookEvent<T> verifyAndParse(
      String signatureHeader, byte[] rawBody, Class<T> dataType) {
    return verifyAndParse(signatureHeader, rawBody, Instant.now(), dataType);
  }

  /**
   * Verifies and parses a webhook delivery into a typed {@code data} payload using an explicit
   * reference instant.
   *
   * @param <T> target data payload type
   * @param signatureHeader value of the {@code X-Webhook-Signature} header
   * @param rawBody exact raw request body bytes
   * @param now reference instant for replay-window validation
   * @param dataType class to deserialize the {@code data} object into
   * @return verified typed webhook event envelope
   */
  public <T> WebhookEvent<T> verifyAndParse(
      String signatureHeader, byte[] rawBody, Instant now, Class<T> dataType) {
    Objects.requireNonNull(now, "Current time is required");
    Objects.requireNonNull(dataType, "Webhook data type is required");
    if (rawBody == null) {
      throw new WebhookSignatureException("Raw webhook body is required");
    }
    int maxBytes =
        PaymosConfigValidator.validateMaxPayloadBytes(config.webhook().maxPayloadBytes());
    if (rawBody.length > maxBytes) {
      throw new PaymosWebhookPayloadTooLargeException(maxBytes, rawBody.length);
    }
    WebhookEvent<JsonNode> jsonEvent =
        withVerifier(
            verifier -> verifier.constructEvent(signatureHeader, rawBody, now, JsonNode.class));
    enforceWebhookEnvironmentParity(jsonEvent);
    if (JsonNode.class.equals(dataType)) {
      @SuppressWarnings("unchecked")
      WebhookEvent<T> typedEvent = (WebhookEvent<T>) jsonEvent;
      return typedEvent;
    }
    return convertData(jsonEvent, dataType);
  }

  private void enforceWebhookEnvironmentParity(WebhookEvent<JsonNode> jsonEvent) {
    final Optional<Boolean> expectedIsTest;
    try {
      expectedIsTest = PaymosConfigValidator.resolveExpectedWebhookIsTest(config);
    } catch (IllegalArgumentException conflict) {
      throw new PaymosWebhookEnvironmentMismatchException();
    }
    enforceWebhookEnvironmentParity(jsonEvent, expectedIsTest);
  }

  private static void enforceWebhookEnvironmentParity(
      WebhookEvent<JsonNode> jsonEvent, Optional<Boolean> expectedIsTest) {
    if (expectedIsTest.isEmpty()) {
      return;
    }
    JsonNode data = jsonEvent.data();
    JsonNode isTestNode = data == null ? null : data.get("is_test");
    if (isTestNode == null
        || !isTestNode.isBoolean()
        || isTestNode.booleanValue() != expectedIsTest.get().booleanValue()) {
      throw new PaymosWebhookEnvironmentMismatchException();
    }
  }

  /**
   * Converts the {@code data} payload of an already-verified {@link JsonNode} webhook event into a
   * typed Paymos SDK record (for example {@link io.paymos.PaymentChannelDeposit}) without
   * re-running HMAC verification or JSON tree parsing.
   *
   * @param <T> target data payload type
   * @param event already-verified JSON webhook event
   * @param dataType target class to deserialize {@code event.data()} into
   * @return typed webhook event preserving the verified envelope metadata
   * @throws PaymosException if {@code event.data()} cannot be converted into {@code dataType}
   */
  public <T> WebhookEvent<T> convertData(WebhookEvent<JsonNode> event, Class<T> dataType) {
    Objects.requireNonNull(event, "Webhook event is required");
    Objects.requireNonNull(dataType, "Webhook data type is required");
    try {
      T typedData = EVENT_DATA_MAPPER.treeToValue(event.data(), dataType);
      return new WebhookEvent<>(
          event.eventId(), event.eventType(), event.version(), event.occurredAt(), typedData);
    } catch (Exception error) {
      throw new PaymosException("Webhook event data is invalid", error);
    }
  }

  /**
   * Maps a webhook verification or parsing exception to a static, safe RFC 9457 Problem Details
   * payload.
   *
   * @param error failure raised during webhook verification or parsing
   * @return safe Problem Details record with no secret or internal error leakage
   */
  public PaymosWebhookProblem toProblemDetails(Throwable error) {
    return PaymosWebhookProblem.fromException(error);
  }

  private <R> R withVerifier(Function<WebhookVerifier, R> action) {
    Instance.Handle<WebhookVerifier> handle = verifierInstance.getHandle();
    try {
      return action.apply(handle.get());
    } finally {
      if (handle != null
          && handle.getBean() != null
          && Dependent.class.equals(handle.getBean().getScope())) {
        handle.destroy();
      }
    }
  }
}
