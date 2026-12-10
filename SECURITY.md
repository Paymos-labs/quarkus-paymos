# Security Policy

## Reporting a Vulnerability

If you discover a security vulnerability in `quarkus-paymos`, please email **support@paymos.io** with a detailed description and reproduction steps. Do not open a public GitHub issue for undisclosed security vulnerabilities.

## Security Design

- **Credential Isolation:** Payment credentials (`pk_*`/`sk_*`) and Payout credentials (`rk_*`/`sk_*`) are bound to distinct CDI beans (`PaymosClient` vs `@PaymosPayout PaymosClient`). Control characters in credentials are rejected, and secrets are never logged, serialized, or echoed in exceptions, health checks, or Problem Details responses.
- **Transport Protection:** `paymos.base-url` enforces `https://` for all non-loopback origins, validates port bounds, rejects embedded userinfo, paths, queries, and fragments, caps HTTP response body size (`paymos.max-response-bytes`), bounds total response transfer to `paymos.timeout`, and enforces `HttpClient.Redirect.NEVER` so signed `Authorization` headers are never forwarded across origins.
- **Fail-Closed Webhook Verification:** `WebhookVerifier` and `PaymosWebhookHelper` validate `X-Webhook-Signature` over exact raw request bytes using constant-time comparison, enforce replay-window tolerance, bound maximum payload size before HMAC/JSON work, and map verification/parsing failures to static RFC 9457 Problem Details without exposing internal state.
