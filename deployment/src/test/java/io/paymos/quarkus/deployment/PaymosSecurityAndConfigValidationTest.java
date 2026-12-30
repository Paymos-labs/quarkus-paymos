package io.paymos.quarkus.deployment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import io.paymos.Invoice;
import io.paymos.PaymentChannelDeposit;
import io.paymos.PaymosApiException;
import io.paymos.PaymosException;
import io.paymos.WebhookEvent;
import io.paymos.WebhookVerifier;
import io.paymos.quarkus.runtime.PaymosBuildTimeConfig;
import io.paymos.quarkus.runtime.PaymosConfigValidator;
import io.paymos.quarkus.runtime.PaymosRuntimeConfig;
import io.paymos.quarkus.runtime.PaymosWebhookEnvironmentMismatchException;
import io.paymos.quarkus.runtime.PaymosWebhookHelper;
import io.paymos.quarkus.runtime.PaymosWebhookProblem;
import io.paymos.quarkus.runtime.PaymosWebhookVerifierProducer;
import io.quarkus.deployment.Capabilities;
import io.quarkus.deployment.Capability;
import io.quarkus.deployment.builditem.ExtensionSslNativeSupportBuildItem;
import io.quarkus.deployment.builditem.FeatureBuildItem;
import io.quarkus.deployment.builditem.nativeimage.ReflectiveClassBuildItem;
import io.quarkus.smallrye.health.deployment.spi.HealthBuildItem;
import jakarta.enterprise.inject.Instance;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.http.HttpHeaders;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

final class PaymosSecurityAndConfigValidationTest {

  @Test
  void baseUrlValidationEnforcesHttpsLoopbackPortsAndNoUserInfoOrPath() {
    assertEquals(
        "https://api.paymos.io", PaymosConfigValidator.validateBaseUrl("https://api.paymos.io"));
    assertEquals(
        "https://api.paymos.io", PaymosConfigValidator.validateBaseUrl("https://api.paymos.io/"));
    assertEquals(
        "https://api.paymos.io",
        PaymosConfigValidator.validateBaseUrl("\u2000https://api.paymos.io\u2000"));
    assertEquals(
        "http://localhost:8080", PaymosConfigValidator.validateBaseUrl("http://localhost:8080"));
    assertEquals(
        "http://127.0.0.1:9000", PaymosConfigValidator.validateBaseUrl("http://127.0.0.1:9000"));
    assertEquals(
        "http://[::1]:9000", PaymosConfigValidator.validateBaseUrl("http://[::1]:9000"));
    assertEquals("http://[::1]", PaymosConfigValidator.validateBaseUrl("http://[::1]"));

    assertThrows(
        IllegalArgumentException.class,
        () -> PaymosConfigValidator.validateBaseUrl("http://api.paymos.io"));
    assertThrows(
        IllegalArgumentException.class,
        () -> PaymosConfigValidator.validateBaseUrl("http://127.0.0.2:8080"));
    assertThrows(
        IllegalArgumentException.class,
        () -> PaymosConfigValidator.validateBaseUrl("http://localhost.evil.com"));
    assertThrows(
        IllegalArgumentException.class,
        () -> PaymosConfigValidator.validateBaseUrl("ftp://api.paymos.io"));
    assertThrows(
        IllegalArgumentException.class,
        () -> PaymosConfigValidator.validateBaseUrl("https://api.paymos.io/v1"));
    assertThrows(
        IllegalArgumentException.class,
        () -> PaymosConfigValidator.validateBaseUrl("https://api.paymos.io?a=1"));
    assertThrows(
        IllegalArgumentException.class,
        () -> PaymosConfigValidator.validateBaseUrl("https://api.paymos.io#frag"));
    assertThrows(
        IllegalArgumentException.class,
        () -> PaymosConfigValidator.validateBaseUrl("https://api.paymos.io:0"));
    assertThrows(
        IllegalArgumentException.class,
        () -> PaymosConfigValidator.validateBaseUrl("https://api.paymos.io:99999"));
    assertThrows(
        IllegalArgumentException.class,
        () -> PaymosConfigValidator.validateBaseUrl("https://api.paymos.io:999999999999"));
    assertThrows(
        IllegalArgumentException.class,
        () -> PaymosConfigValidator.validateBaseUrl("https://api.paymos.io:"));
    assertThrows(
        IllegalArgumentException.class,
        () -> PaymosConfigValidator.validateBaseUrl("http://[::1]:"));
    assertThrows(
        IllegalArgumentException.class, () -> PaymosConfigValidator.validateBaseUrl(" "));

    IllegalArgumentException userInfoError =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                PaymosConfigValidator.validateBaseUrl(
                    "https://user:super_secret_pw@api.paymos.io"));
    assertFalse(userInfoError.getMessage().contains("super_secret_pw"));

    IllegalArgumentException loopbackUserInfoError =
        assertThrows(
            IllegalArgumentException.class,
            () -> PaymosConfigValidator.validateBaseUrl("http://user:loopback_pw@localhost:8080"));
    assertFalse(loopbackUserInfoError.getMessage().contains("loopback_pw"));
  }

  @Test
  void credentialsRejectControlCharactersWithoutEchoingValues() {
    IllegalArgumentException keyError =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                PaymosConfigValidator.requireCredentials(
                    Optional.of("pk_live_abc\r\nInjected"),
                    Optional.of("sk_live_valid"),
                    "Payment API",
                    "paymos.api-key",
                    "paymos.api-secret"));
    assertTrue(keyError.getMessage().contains("paymos.api-key"));
    assertFalse(keyError.getMessage().contains("pk_live_abc"));

    IllegalArgumentException secretError =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                PaymosConfigValidator.requireCredentials(
                    Optional.of("pk_live_valid"),
                    Optional.of("sk_live_secret\nline2"),
                    "Payment API",
                    "paymos.api-key",
                    "paymos.api-secret"));
    assertTrue(secretError.getMessage().contains("paymos.api-secret"));
    assertFalse(secretError.getMessage().contains("sk_live_secret"));

    IllegalArgumentException webhookError =
        assertThrows(
            IllegalArgumentException.class,
            () -> PaymosConfigValidator.requireWebhookSecret(Optional.of("whsec_bad\u0000secret")));
    assertTrue(webhookError.getMessage().contains("paymos.webhook.secret"));
    assertFalse(webhookError.getMessage().contains("whsec_bad"));

    IllegalArgumentException nullError =
        assertThrows(
            IllegalArgumentException.class,
            () -> PaymosConfigValidator.validateNoControlCharacters(null, "paymos.api-key"));
    assertTrue(nullError.getMessage().contains("paymos.api-key"));
  }

  @Test
  void numericAndDurationBoundsAreValidated() {
    assertEquals(0, PaymosConfigValidator.validateMaxRetries(0));
    assertEquals(10, PaymosConfigValidator.validateMaxRetries(10));
    assertThrows(IllegalArgumentException.class, () -> PaymosConfigValidator.validateMaxRetries(-1));
    assertThrows(IllegalArgumentException.class, () -> PaymosConfigValidator.validateMaxRetries(11));

    assertEquals(Duration.ZERO, PaymosConfigValidator.validateRetryBaseDelay(Duration.ZERO));
    assertThrows(
        IllegalArgumentException.class,
        () -> PaymosConfigValidator.validateRetryBaseDelay(Duration.ofMillis(-1)));

    assertEquals(Duration.ofSeconds(1), PaymosConfigValidator.validateTimeout(Duration.ofSeconds(1)));
    assertThrows(
        IllegalArgumentException.class, () -> PaymosConfigValidator.validateTimeout(Duration.ZERO));
    assertThrows(
        IllegalArgumentException.class,
        () -> PaymosConfigValidator.validateTimeout(Duration.ofSeconds(-5)));

    assertEquals(1024, PaymosConfigValidator.validateMaxResponseBytes(1024));
    assertThrows(
        IllegalArgumentException.class, () -> PaymosConfigValidator.validateMaxResponseBytes(0));
    assertThrows(
        IllegalArgumentException.class, () -> PaymosConfigValidator.validateMaxResponseBytes(-1));

    assertEquals(
        Duration.ofSeconds(5),
        PaymosConfigValidator.validateConnectivityTimeout(Duration.ofSeconds(5)));
    assertThrows(
        IllegalArgumentException.class,
        () -> PaymosConfigValidator.validateConnectivityTimeout(Duration.ZERO));
    assertThrows(
        IllegalArgumentException.class,
        () -> PaymosConfigValidator.validateConnectivityTimeout(Duration.ofMillis(-10)));

    assertEquals(Duration.ZERO, PaymosConfigValidator.validateWebhookTolerance(Duration.ZERO));
    assertThrows(
        IllegalArgumentException.class,
        () -> PaymosConfigValidator.validateWebhookTolerance(Duration.ofSeconds(-1)));

    assertEquals(1024, PaymosConfigValidator.validateMaxPayloadBytes(1024));
    assertThrows(
        IllegalArgumentException.class, () -> PaymosConfigValidator.validateMaxPayloadBytes(0));
    assertThrows(
        IllegalArgumentException.class, () -> PaymosConfigValidator.validateMaxPayloadBytes(-10));
  }

  @Test
  void credentialPairToStringRedactsSecrets() {
    PaymosConfigValidator.CredentialPair pair =
        new PaymosConfigValidator.CredentialPair("pk_live_123", "sk_live_very_secret");
    assertFalse(pair.toString().contains("pk_live_123"));
    assertFalse(pair.toString().contains("sk_live_very_secret"));
  }

  @Test
  void webhookProblemMasksUnexpectedAndApiExceptionsWithoutSecretLeakage() {
    PaymosWebhookProblem masked =
        PaymosWebhookProblem.fromException(
            new IllegalStateException("internal failure with whsec_leaked_secret_value"));
    assertEquals(401, masked.status());
    assertEquals("invalid_signature", masked.code());
    assertFalse(masked.detail().contains("whsec_leaked_secret_value"));
    assertFalse(masked.toString().contains("whsec_leaked_secret_value"));

    PaymosApiException upstreamApiError =
        new PaymosApiException(
            503,
            "{\"type\":\"about:blank\",\"title\":\"Service Unavailable\",\"status\":503,"
                + "\"detail\":\"Upstream error\",\"code\":\"service_unavailable\"}",
            HttpHeaders.of(Map.of(), (a, b) -> true));
    PaymosWebhookProblem fromApiError = PaymosWebhookProblem.fromException(upstreamApiError);
    assertNotEquals(400, fromApiError.status());
    assertNotEquals("invalid_payload", fromApiError.code());

    PaymosWebhookProblem badPayload =
        PaymosWebhookProblem.fromException(new PaymosException("malformed json with raw secret"));
    assertEquals(400, badPayload.status());
    assertEquals("invalid_payload", badPayload.code());
    assertFalse(badPayload.detail().contains("raw secret"));

    PaymosWebhookProblem envMismatch =
        PaymosWebhookProblem.fromException(
            new PaymosWebhookEnvironmentMismatchException("whsec_live_secret_must_not_leak"));
    assertEquals(403, envMismatch.status());
    assertEquals("Forbidden", envMismatch.title());
    assertEquals("environment_mismatch", envMismatch.code());
    assertEquals("https://paymos.io/docs/errors/codes#environment_mismatch", envMismatch.type());
    assertFalse(envMismatch.detail().contains("whsec_live_secret_must_not_leak"));
  }

  @Test
  void webhookEnvironmentParityValidatesPaymentPayoutAndSecretPrefixesWithoutLeakingValues() {
    assertEquals(
        Optional.of(Boolean.FALSE),
        PaymosConfigValidator.resolveExpectedWebhookIsTest(
            Optional.of("pk_live_1"), Optional.empty(), Optional.of("whsec_live_1")));
    assertEquals(
        Optional.of(Boolean.TRUE),
        PaymosConfigValidator.resolveExpectedWebhookIsTest(
            Optional.of("pk_test_1"), Optional.empty(), Optional.of("whsec_test_1")));
    assertEquals(
        Optional.of(Boolean.FALSE),
        PaymosConfigValidator.resolveExpectedWebhookIsTest(
            Optional.empty(), Optional.of("rk_live_1"), Optional.of("whsec_generic_1")));
    assertEquals(
        Optional.of(Boolean.TRUE),
        PaymosConfigValidator.resolveExpectedWebhookIsTest(
            Optional.empty(), Optional.of("rk_test_1"), Optional.of("whsec_test_1")));
    assertEquals(
        Optional.of(Boolean.FALSE),
        PaymosConfigValidator.resolveExpectedWebhookIsTest(
            Optional.empty(), Optional.empty(), Optional.of("whsec_live_only_1")));
    assertEquals(
        Optional.of(Boolean.TRUE),
        PaymosConfigValidator.resolveExpectedWebhookIsTest(
            Optional.empty(), Optional.empty(), Optional.of("whsec_test_only_1")));
    assertEquals(
        Optional.empty(),
        PaymosConfigValidator.resolveExpectedWebhookIsTest(
            Optional.empty(), Optional.empty(), Optional.of("whsec_generic_only_1")));

    // Payment key vs webhook secret mismatch
    IllegalArgumentException paymentMismatch =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                PaymosConfigValidator.resolveExpectedWebhookIsTest(
                    Optional.of("pk_live_secret_key"),
                    Optional.empty(),
                    Optional.of("whsec_test_secret_val")));
    assertFalse(paymentMismatch.getMessage().contains("pk_live_secret_key"));
    assertFalse(paymentMismatch.getMessage().contains("whsec_test_secret_val"));

    // Payout key vs webhook secret mismatch
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PaymosConfigValidator.resolveExpectedWebhookIsTest(
                Optional.empty(),
                Optional.of("rk_live_payout_1"),
                Optional.of("whsec_test_secret_val")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PaymosConfigValidator.resolveExpectedWebhookIsTest(
                Optional.empty(),
                Optional.of("rk_test_payout_1"),
                Optional.of("whsec_live_secret_val")));

    // Payment key vs payout key mismatch
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PaymosConfigValidator.resolveExpectedWebhookIsTest(
                Optional.of("pk_live_1"),
                Optional.of("rk_test_1"),
                Optional.of("whsec_generic_1")));

    // Rotated previous webhook secret mismatch against api key and primary secret
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PaymosConfigValidator.resolveExpectedWebhookIsTest(
                Optional.of("pk_live_1"),
                Optional.empty(),
                Optional.of("whsec_live_1"),
                Optional.of("whsec_test_prev_1")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            PaymosConfigValidator.resolveExpectedWebhookIsTest(
                Optional.empty(),
                Optional.empty(),
                Optional.of("whsec_live_1"),
                Optional.of("whsec_test_prev_1")));

    // PaymosWebhookVerifierProducer enforces parity for both payment and payout keys
    PaymosRuntimeConfig conflictingPaymentConfig =
        runtimeConfig(
            Optional.of("pk_live_1"), Optional.empty(), Optional.of("whsec_test_mismatch"));
    assertThrows(
        IllegalArgumentException.class,
        () -> new PaymosWebhookVerifierProducer(conflictingPaymentConfig).webhookVerifier());

    PaymosRuntimeConfig conflictingPayoutConfig =
        runtimeConfig(
            Optional.empty(), Optional.of("rk_live_1"), Optional.of("whsec_test_mismatch"));
    assertThrows(
        IllegalArgumentException.class,
        () -> new PaymosWebhookVerifierProducer(conflictingPayoutConfig).webhookVerifier());
  }

  @Test
  void webhookHelperEnforcesJsonNodeStrictBooleanParityBeforeConvertData() throws Exception {
    long ts = 1735689600L;
    Instant now = Instant.ofEpochSecond(ts);
    String genericSecret = "whsec_quarkus_generic_parity_001";

    // Payment live key + generic secret requires strict boolean is_test == false
    PaymosRuntimeConfig livePaymentConfig =
        runtimeConfig(Optional.of("pk_live_1"), Optional.empty(), Optional.of(genericSecret));
    WebhookVerifier verifier =
        new PaymosWebhookVerifierProducer(livePaymentConfig).webhookVerifier();
    PaymosWebhookHelper helper =
        new PaymosWebhookHelper(livePaymentConfig, singleVerifierInstance(verifier));

    String liveDepositJson = depositPayloadJson("evt_live_ok", "false");
    byte[] liveBytes = liveDepositJson.getBytes(StandardCharsets.UTF_8);
    String liveSig = signHeader(genericSecret, ts, liveDepositJson);
    assertTrue(helper.verify(liveSig, liveBytes, now));
    WebhookEvent<JsonNode> jsonEvent = helper.verifyAndParse(liveSig, liveBytes, now);
    assertEquals("evt_live_ok", jsonEvent.eventId());
    WebhookEvent<PaymentChannelDeposit> typedEvent =
        helper.verifyAndParse(liveSig, liveBytes, now, PaymentChannelDeposit.class);
    assertEquals("pcd_parity_1", typedEvent.data().id());
    assertFalse(typedEvent.data().isTest());

    // Mismatched boolean, string "false", numeric 0, null, and missing is_test MUST ALL throw 403
    // PaymosWebhookEnvironmentMismatchException BEFORE convertData even when deserializing DTOs
    for (String badIsTestLiteral : List.of("true", "\"false\"", "0", "null", "")) {
      String badJson = depositPayloadJson("evt_live_bad", badIsTestLiteral);
      byte[] badBytes = badJson.getBytes(StandardCharsets.UTF_8);
      String badSig = signHeader(genericSecret, ts, badJson);

      assertFalse(helper.verify(badSig, badBytes, now));

      PaymosWebhookEnvironmentMismatchException jsonErr =
          assertThrows(
              PaymosWebhookEnvironmentMismatchException.class,
              () -> helper.verifyAndParse(badSig, badBytes, now));
      PaymosWebhookProblem problem = helper.toProblemDetails(jsonErr);
      assertEquals(403, problem.status());
      assertEquals("environment_mismatch", problem.code());

      assertThrows(
          PaymosWebhookEnvironmentMismatchException.class,
          () -> helper.verifyAndParse(badSig, badBytes, now, PaymentChannelDeposit.class));
    }

    // Payout-only live key (rk_live_*) + generic secret also enforces strict boolean is_test == false
    PaymosRuntimeConfig payoutOnlyConfig =
        runtimeConfig(Optional.empty(), Optional.of("rk_live_only_1"), Optional.of(genericSecret));
    PaymosWebhookHelper payoutHelper =
        new PaymosWebhookHelper(
            payoutOnlyConfig,
            singleVerifierInstance(
                new PaymosWebhookVerifierProducer(payoutOnlyConfig).webhookVerifier()));
    String sandboxJson = depositPayloadJson("evt_payout_reject", "true");
    byte[] sandboxBytes = sandboxJson.getBytes(StandardCharsets.UTF_8);
    String sandboxSig = signHeader(genericSecret, ts, sandboxJson);
    assertThrows(
        PaymosWebhookEnvironmentMismatchException.class,
        () -> payoutHelper.verifyAndParse(sandboxSig, sandboxBytes, now));
  }

  @Test
  void processorRegistersSslNativeSupportReflectionAndConditionalHealthCheck() {
    PaymosProcessor processor = new PaymosProcessor();
    FeatureBuildItem feature = processor.feature();
    assertEquals("paymos", feature.getName());

    ExtensionSslNativeSupportBuildItem ssl = processor.sslNativeSupport();
    assertEquals("paymos", ssl.getExtension());

    PaymosBuildTimeConfig enabledConfig = () -> () -> true;
    Capabilities withoutHealth = new Capabilities(Set.of());
    List<HealthBuildItem> producedWithoutHealth = new ArrayList<>();
    processor.registerHealthCheck(withoutHealth, enabledConfig, producedWithoutHealth::add);
    assertTrue(producedWithoutHealth.isEmpty());

    Capabilities withHealth = new Capabilities(Set.of(Capability.SMALLRYE_HEALTH));
    List<HealthBuildItem> producedWithHealth = new ArrayList<>();
    processor.registerHealthCheck(withHealth, enabledConfig, producedWithHealth::add);
    assertEquals(1, producedWithHealth.size());
    assertEquals(
        PaymosProcessor.HEALTH_CHECK_CLASS, producedWithHealth.get(0).getHealthCheckClass());

    ReflectiveClassBuildItem reflective = processor.registerForReflection();
    assertTrue(reflective.getClassNames().contains(Invoice.class.getName()));
    assertTrue(reflective.getClassNames().contains(Invoice.InvoiceProduct.class.getName()));
    assertTrue(reflective.getClassNames().contains(PaymentChannelDeposit.class.getName()));
    assertTrue(reflective.getClassNames().contains(PaymosWebhookProblem.class.getName()));
  }

  @Test
  void buildTimeConfigCustomizerMatchesRuntimeConfigKeysExactly() {
    Set<String> expectedRuntimeKeys = new HashSet<>();
    collectConfigKeys(PaymosRuntimeConfig.class, "paymos", expectedRuntimeKeys);
    assertEquals(expectedRuntimeKeys, PaymosBuildTimeConfigCustomizer.IGNORED_RUNTIME_KEYS);
  }

  private static void collectConfigKeys(Class<?> configInterface, String prefix, Set<String> out) {
    for (Method method : configInterface.getDeclaredMethods()) {
      if (method.isSynthetic() || method.isDefault() || method.getParameterCount() != 0) {
        continue;
      }
      String property = prefix + "." + toKebabCase(method.getName());
      Class<?> returnType = method.getReturnType();
      if (returnType.isInterface()
          && returnType.getPackageName().startsWith("io.paymos.quarkus.runtime")) {
        collectConfigKeys(returnType, property, out);
      } else {
        out.add(property);
      }
    }
  }

  private static String toKebabCase(String camelCase) {
    StringBuilder out = new StringBuilder(camelCase.length() + 4);
    for (int i = 0; i < camelCase.length(); i++) {
      char ch = camelCase.charAt(i);
      if (Character.isUpperCase(ch)) {
        out.append('-').append(Character.toLowerCase(ch));
      } else {
        out.append(ch);
      }
    }
    return out.toString();
  }

  private static String depositPayloadJson(String eventId, String isTestLiteral) {
    String isTestEntry = isTestLiteral.isEmpty() ? "" : "\"is_test\":" + isTestLiteral + ",";
    return "{"
        + "\"event_id\":\""
        + eventId
        + "\","
        + "\"event_type\":\"payment_channel.deposit.confirmed\","
        + "\"version\":1,"
        + "\"occurred_at\":1735689600,"
        + "\"data\":{"
        + "\"id\":\"pcd_parity_1\","
        + "\"payment_channel_id\":\"pc_1\","
        + "\"project_id\":\"prj_1\","
        + "\"payment_channel_external_id\":\"cust_1\","
        + "\"status\":\"confirmed\","
        + "\"is_final\":true,"
        + isTestEntry
        + "\"currency\":\"USDT\","
        + "\"network\":\"TRC20\","
        + "\"chain_id\":728126428,"
        + "\"contract_address\":\"TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t\","
        + "\"gross\":\"100.00\","
        + "\"fee\":\"1.00\","
        + "\"net\":\"99.00\","
        + "\"applied_fee_percent\":1.0,"
        + "\"customer_fee_percent\":0,"
        + "\"tx_hash\":\"0xabc123\","
        + "\"transfer_id\":\"trf_1\","
        + "\"source_address\":\"TFrom1\","
        + "\"destination_address\":\"TDest1\","
        + "\"block_height\":123456,"
        + "\"created_at\":1735689500,"
        + "\"updated_at\":1735689600,"
        + "\"confirmed_at\":1735689600"
        + "}}";
  }

  private static String signHeader(String secret, long ts, String payload) throws Exception {
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    String sig =
        HexFormat.of()
            .formatHex(mac.doFinal((ts + "." + payload).getBytes(StandardCharsets.UTF_8)));
    return "t=" + ts + ",v1=" + sig;
  }

  private static PaymosRuntimeConfig runtimeConfig(
      Optional<String> paymentApiKey,
      Optional<String> payoutApiKey,
      Optional<String> webhookSecret) {
    PaymosRuntimeConfig.PayoutConfig payout =
        new PaymosRuntimeConfig.PayoutConfig() {
          @Override
          public Optional<String> apiKey() {
            return payoutApiKey;
          }

          @Override
          public Optional<String> apiSecret() {
            return Optional.empty();
          }
        };
    PaymosRuntimeConfig.WebhookConfig webhook =
        new PaymosRuntimeConfig.WebhookConfig() {
          @Override
          public Optional<String> secret() {
            return webhookSecret;
          }

          @Override
          public Duration tolerance() {
            return Duration.ofMinutes(5);
          }

          @Override
          public int maxPayloadBytes() {
            return 1048576;
          }
        };
    PaymosRuntimeConfig.HealthRuntimeConfig health =
        new PaymosRuntimeConfig.HealthRuntimeConfig() {
          @Override
          public boolean checkConnectivity() {
            return false;
          }

          @Override
          public Duration connectivityTimeout() {
            return Duration.ofSeconds(5);
          }
        };
    return new PaymosRuntimeConfig() {
      @Override
      public Optional<String> apiKey() {
        return paymentApiKey;
      }

      @Override
      public Optional<String> apiSecret() {
        return Optional.empty();
      }

      @Override
      public String baseUrl() {
        return "https://api.paymos.io";
      }

      @Override
      public int maxRetries() {
        return 2;
      }

      @Override
      public Duration retryBaseDelay() {
        return Duration.ofMillis(150);
      }

      @Override
      public Duration timeout() {
        return Duration.ofSeconds(30);
      }

      @Override
      public int maxResponseBytes() {
        return 10485760;
      }

      @Override
      public PayoutConfig payout() {
        return payout;
      }

      @Override
      public WebhookConfig webhook() {
        return webhook;
      }

      @Override
      public HealthRuntimeConfig health() {
        return health;
      }
    };
  }

  @SuppressWarnings("unchecked")
  private static Instance<WebhookVerifier> singleVerifierInstance(WebhookVerifier verifier) {
    ClassLoader loader = PaymosSecurityAndConfigValidationTest.class.getClassLoader();
    Object handleProxy =
        Proxy.newProxyInstance(
            loader,
            new Class<?>[] {Instance.Handle.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "get" -> verifier;
                  case "getBean", "destroy", "close" -> null;
                  case "toString" -> "StubHandle";
                  case "hashCode" -> System.identityHashCode(proxy);
                  case "equals" -> proxy == args[0];
                  default -> null;
                });
    return (Instance<WebhookVerifier>)
        Proxy.newProxyInstance(
            loader,
            new Class<?>[] {Instance.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "isUnsatisfied", "isAmbiguous" -> Boolean.FALSE;
                  case "isResolvable" -> Boolean.TRUE;
                  case "getHandle" -> handleProxy;
                  case "get" -> verifier;
                  case "toString" -> "StubInstance";
                  case "hashCode" -> System.identityHashCode(proxy);
                  case "equals" -> proxy == args[0];
                  default -> null;
                });
  }
}
