package io.paymos.quarkus.deployment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.paymos.Invoice;
import io.paymos.PaymentChannelDeposit;
import io.paymos.PaymosApiException;
import io.paymos.PaymosException;
import io.paymos.quarkus.runtime.PaymosBuildTimeConfig;
import io.paymos.quarkus.runtime.PaymosConfigValidator;
import io.paymos.quarkus.runtime.PaymosRuntimeConfig;
import io.paymos.quarkus.runtime.PaymosWebhookProblem;
import io.quarkus.deployment.Capabilities;
import io.quarkus.deployment.Capability;
import io.quarkus.deployment.builditem.ExtensionSslNativeSupportBuildItem;
import io.quarkus.deployment.builditem.FeatureBuildItem;
import io.quarkus.deployment.builditem.nativeimage.ReflectiveClassBuildItem;
import io.quarkus.smallrye.health.deployment.spi.HealthBuildItem;
import java.lang.reflect.Method;
import java.net.http.HttpHeaders;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
}
