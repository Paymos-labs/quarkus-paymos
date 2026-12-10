# Paymos Quarkus Extension

Official Quarkus 3 extension for [Paymos](https://paymos.io) — accept stablecoin (`USDT`, `USDC`, `USD1`, `DAI`) and gold-backed `XAUT` payments across 13 mainnet deposit networks (and 11 withdrawal networks; `NEAR` and `SUI` are deposit-only), with 45 fiat pricing currencies, 1.0% standard incoming fee (0–100% configurable customer pass-through), and 0% Paymos withdrawal commission (subsidised network fee only).

Built on the published [`io.paymos:paymos-java`](https://central.sonatype.com/artifact/io.paymos/paymos-java) SDK (`1.6.3`), providing:

- **CDI-managed `PaymosClient`** (`@Inject PaymosClient`) for Payment operations (`invoices`, `refunds`, `paymentChannels`, `paymentChannelDeposits`, `system`).
- **Isolated Payout client** (`@Inject @PaymosPayout PaymosClient`) for Payout operations (`withdrawals`, `balances`) using separate `rk_*`/`sk_*` credentials.
- **HMAC-SHA256 webhook verification** (`@Inject WebhookVerifier` and `@Inject PaymosWebhookHelper`) over exact raw request bytes (`X-Webhook-Signature: t={unix},v1={hex}`), with dual-`v1=` secret rotation, replay window enforcement, bounded payload size protection, typed data conversion (`convertData`), and safe RFC 9457 Problem Details error mapping across all 18 canonical Paymos webhook events.
- **Optional SmallRye Health readiness check** automatically enabled when `quarkus-smallrye-health` is on the classpath, with opt-in bounded non-retrying `GET /v1/time` connectivity probes and zero secret exposure.
- **GraalVM native-image support** with SSL/TLS enabled (`ExtensionSslNativeSupportBuildItem`) and reflection metadata pre-registered for all `io.paymos` request/response records and webhook envelopes.

## Installation

Add the extension to your Quarkus 3 (`3.15+`) Maven project (Java 17+):

```xml
<dependency>
  <groupId>io.paymos</groupId>
  <artifactId>quarkus-paymos</artifactId>
  <version>1.0.0</version>
</dependency>
```

Or with Gradle:

```kotlin
implementation("io.paymos:quarkus-paymos:1.0.0")
```

## Configuration

Both Sandbox (`pk_test_*` / `rk_test_*` with `sk_test_*`) and Production (`pk_live_*` / `rk_live_*` with `sk_live_*`) credentials authenticate against the single origin `https://api.paymos.io`.

```properties
# Payment-scoped credentials (invoices, refunds, payment channels)
paymos.api-key=${PAYMOS_API_KEY}
paymos.api-secret=${PAYMOS_API_SECRET}

# Optional Payout-scoped credentials (withdrawals, balances)
paymos.payout.api-key=${PAYMOS_PAYOUT_API_KEY}
paymos.payout.api-secret=${PAYMOS_PAYOUT_API_SECRET}

# Optional inbound webhook signing secret
paymos.webhook.secret=${PAYMOS_WEBHOOK_SECRET}
```

### All Configuration Properties

| Property | Phase | Default | Description |
| --- | --- | --- | --- |
| `paymos.api-key` | Runtime | *(none)* | Payment API key (`pk_live_*` or `pk_test_*`) |
| `paymos.api-secret` | Runtime | *(none)* | Payment API secret (`sk_live_*` or `sk_test_*`) |
| `paymos.payout.api-key` | Runtime | *(none)* | Payout API key (`rk_live_*` or `rk_test_*`) |
| `paymos.payout.api-secret` | Runtime | *(none)* | Payout API secret (`sk_live_*` or `sk_test_*`) |
| `paymos.base-url` | Runtime | `https://api.paymos.io` | API origin (HTTPS required; plain HTTP allowed only for loopback tests) |
| `paymos.max-retries` | Runtime | `2` | Maximum automatic retries for safe requests and HTTP 429 (`0..10`) |
| `paymos.retry-base-delay` | Runtime | `150ms` | Base exponential backoff delay (non-negative) |
| `paymos.timeout` | Runtime | `30s` | Per-request total HTTP deadline including full body (positive) |
| `paymos.max-response-bytes` | Runtime | `10485760` | Maximum HTTP response body size in bytes (10 MiB default) |
| `paymos.webhook.secret` | Runtime | *(none)* | Webhook signing secret (`whsec_*`) |
| `paymos.webhook.tolerance` | Runtime | `5m` | Maximum timestamp skew / replay tolerance (non-negative) |
| `paymos.webhook.max-payload-bytes` | Runtime | `1048576` | Maximum raw webhook payload size in bytes (1 MiB default) |
| `paymos.health.enabled` | Build time | `true` | Register SmallRye Health readiness check when `quarkus-smallrye-health` is present |
| `paymos.health.check-connectivity` | Runtime | `false` | When `true`, readiness check calls `GET /v1/time` (0 retries) in addition to verifying configuration |
| `paymos.health.connectivity-timeout` | Runtime | `5s` | Maximum timeout for live readiness `GET /v1/time` probes (capped by `paymos.timeout`) |

All beans (`PaymosClient`, `@PaymosPayout PaymosClient`, `PaymosClient.Transport`, and `WebhookVerifier`) are instantiated lazily and annotated with `@DefaultBean`. A webhook-only or payment-only service does not need unused credential groups configured.

## Usage

### Creating Invoices (Payment Client)

```java
import io.paymos.CreateInvoiceRequest;
import io.paymos.Invoice;
import io.paymos.PaymosClient;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.List;

@ApplicationScoped
public class CheckoutService {

  @Inject PaymosClient paymos;

  public Invoice createOrderInvoice(String projectId, String orderId) {
    return paymos.invoices.create(
        CreateInvoiceRequest.builder()
            .projectId(projectId)
            .amount("49.00")
            .currency("USD")
            .externalOrderId(orderId)
            .products(
                List.of(
                    new Invoice.InvoiceProduct(
                        "Pro Subscription", "30-day access", 1, "49.00")))
            .build());
  }
}
```

### Sending Withdrawals and Reading Balances (Payout Client)

```java
import io.paymos.Balance;
import io.paymos.CreateWithdrawalRequest;
import io.paymos.PaymosClient;
import io.paymos.Withdrawal;
import io.paymos.quarkus.runtime.PaymosPayout;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.List;

@ApplicationScoped
public class TreasuryService {

  @Inject @PaymosPayout PaymosClient payoutClient;

  public List<Balance> balances() {
    return payoutClient.balances.get();
  }

  public Withdrawal withdraw(String address, String amount, String externalOrderId) {
    return payoutClient.withdrawals.create(
        new CreateWithdrawalRequest(address, "TRC20", "USDT", amount, externalOrderId));
  }
}
```

### Verifying Webhooks (Raw Request Bytes)

Always verify the exact raw request bytes against the `X-Webhook-Signature` header before deserializing JSON, keep business fulfillment outside the signature-verification `try/catch` (so transient database or downstream errors return HTTP `500` and trigger Paymos retries), and key fulfillment on the resource ID (`inv_`, `wdr_`, `pc_`, `pcd_`) alongside deduplicating `evt_` deliveries:

```java
import com.fasterxml.jackson.databind.JsonNode;
import io.paymos.PaymentChannelDeposit;
import io.paymos.WebhookEvent;
import io.paymos.quarkus.runtime.PaymosWebhookHelper;
import io.paymos.quarkus.runtime.PaymosWebhookProblem;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

@Path("/webhooks/paymos")
public class PaymosWebhookResource {

  @Inject PaymosWebhookHelper webhookHelper;

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  public Response receive(
      @HeaderParam(PaymosWebhookHelper.SIGNATURE_HEADER) String signature,
      byte[] rawBody) {
    final WebhookEvent<JsonNode> event;
    try {
      event = webhookHelper.verifyAndParse(signature, rawBody);
    } catch (RuntimeException error) {
      PaymosWebhookProblem problem = webhookHelper.toProblemDetails(error);
      return Response.status(problem.status())
          .type(PaymosWebhookProblem.CONTENT_TYPE)
          .header("X-Content-Type-Options", "nosniff")
          .header("Cache-Control", "no-store")
          .entity(problem)
          .build();
    }

    // Keep business fulfillment outside the verification try/catch so database
    // or downstream failures return HTTP 500 and trigger Paymos retries.
    switch (event.eventType()) {
      case "invoice.paid", "invoice.paid_over" -> {
        String invoiceId = event.data().path("invoice_id").asText();
        // Credit order idempotently inside a database transaction
      }
      case "payment_channel.deposit.confirmed" -> {
        PaymentChannelDeposit deposit =
            webhookHelper.convertData(event, PaymentChannelDeposit.class).data();
        if (deposit.isFinal()) {
          // Credit customer balance idempotently by deposit.id() (pcd_...)
        }
      }
      default -> {
        // Acknowledge unhandled event types
      }
    }
    return Response.ok().build();
  }
}
```

## SmallRye Health Readiness Check

When `io.quarkus:quarkus-smallrye-health` is present in your application, the extension registers a `@Readiness` health check named `Paymos API`:

- **Default (`paymos.health.check-connectivity=false`):** verifies that Paymos configuration is valid, rejects partially configured credential pairs, and confirms at least one capability (Payment, Payout, or Webhook) is configured without making outbound HTTP calls.
- **Opt-in live probe (`paymos.health.check-connectivity=true`):** calls `GET /v1/time` with 0 retries and a bounded `paymos.health.connectivity-timeout` (default `5s`, capped by `paymos.timeout`) using the Payment or Payout credentials (or a custom CDI `PaymosClient`), reporting `serverTime` on `UP`, or safe status/kind codes on `DOWN`.
- Secrets, API keys, base URLs, and raw upstream error bodies are never included in health check responses.

Disable the health check at build time with `paymos.health.enabled=false`.

## Documentation & Resources

- [Paymos](https://paymos.io)
- [Server SDKs Documentation](https://paymos.io/docs/server-sdks)
- [Webhook Verification Guide](https://paymos.io/docs/webhooks/verify)
- [Sandbox & Testing Guide](https://paymos.io/docs/testing)

## License

MIT License — see [LICENSE](LICENSE).
