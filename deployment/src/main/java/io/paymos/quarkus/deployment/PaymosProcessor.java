package io.paymos.quarkus.deployment;

import io.paymos.Balance;
import io.paymos.CreateInvoiceRequest;
import io.paymos.CreatePaymentChannelRequest;
import io.paymos.CreateWithdrawalRequest;
import io.paymos.Invoice;
import io.paymos.InvoiceListItem;
import io.paymos.InvoiceStatus;
import io.paymos.Page;
import io.paymos.PaymentChannel;
import io.paymos.PaymentChannelDeposit;
import io.paymos.PaymentChannelDepositFeedBlockage;
import io.paymos.PaymentChannelDepositFeedPage;
import io.paymos.PaymentChannelNetwork;
import io.paymos.PaymentChannelToken;
import io.paymos.PaymosApiException;
import io.paymos.Refund;
import io.paymos.RefundMode;
import io.paymos.ServerTime;
import io.paymos.SimulateDepositRequest;
import io.paymos.SimulateDepositStage;
import io.paymos.WebhookEvent;
import io.paymos.Withdrawal;
import io.paymos.WithdrawalStatus;
import io.paymos.quarkus.runtime.PaymosBuildTimeConfig;
import io.paymos.quarkus.runtime.PaymosClientProducer;
import io.paymos.quarkus.runtime.PaymosRuntimeConfigBuilder;
import io.paymos.quarkus.runtime.PaymosWebhookHelper;
import io.paymos.quarkus.runtime.PaymosWebhookProblem;
import io.paymos.quarkus.runtime.PaymosWebhookVerifierProducer;
import io.quarkus.arc.deployment.AdditionalBeanBuildItem;
import io.quarkus.deployment.Capabilities;
import io.quarkus.deployment.Capability;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.builditem.ExtensionSslNativeSupportBuildItem;
import io.quarkus.deployment.builditem.FeatureBuildItem;
import io.quarkus.deployment.builditem.RunTimeConfigBuilderBuildItem;
import io.quarkus.deployment.builditem.nativeimage.ReflectiveClassBuildItem;
import io.quarkus.smallrye.health.deployment.spi.HealthBuildItem;

/**
 * Quarkus build-time processor registering Paymos CDI producers, GraalVM native SSL support,
 * optional SmallRye Health readiness checks, and GraalVM native-image reflection metadata for
 * {@code io.paymos:paymos-java} DTOs.
 */
public class PaymosProcessor {

  static final String FEATURE = "paymos";
  static final String HEALTH_CHECK_CLASS =
      "io.paymos.quarkus.runtime.health.PaymosReadinessHealthCheck";

  @BuildStep
  FeatureBuildItem feature() {
    return new FeatureBuildItem(FEATURE);
  }

  @BuildStep
  ExtensionSslNativeSupportBuildItem sslNativeSupport() {
    return new ExtensionSslNativeSupportBuildItem(FEATURE);
  }

  @BuildStep
  RunTimeConfigBuilderBuildItem runtimeConfigBuilder() {
    return new RunTimeConfigBuilderBuildItem(PaymosRuntimeConfigBuilder.class.getName());
  }

  @BuildStep
  AdditionalBeanBuildItem registerBeans() {
    return AdditionalBeanBuildItem.builder()
        .addBeanClasses(
            PaymosClientProducer.class,
            PaymosWebhookVerifierProducer.class,
            PaymosWebhookHelper.class)
        .setUnremovable()
        .build();
  }

  @BuildStep
  void registerHealthCheck(
      Capabilities capabilities,
      PaymosBuildTimeConfig buildTimeConfig,
      BuildProducer<HealthBuildItem> health) {
    if (capabilities.isPresent(Capability.SMALLRYE_HEALTH) && buildTimeConfig.health().enabled()) {
      health.produce(new HealthBuildItem(HEALTH_CHECK_CLASS, true));
    }
  }

  @BuildStep
  ReflectiveClassBuildItem registerForReflection() {
    return ReflectiveClassBuildItem.builder(
            Balance.class,
            CreateInvoiceRequest.class,
            CreatePaymentChannelRequest.class,
            CreateWithdrawalRequest.class,
            Invoice.class,
            Invoice.InvoiceProduct.class,
            Invoice.Order.class,
            Invoice.Payment.class,
            Invoice.Transfer.class,
            InvoiceListItem.class,
            InvoiceStatus.class,
            Page.class,
            PaymentChannel.class,
            PaymentChannelDeposit.class,
            PaymentChannelDepositFeedBlockage.class,
            PaymentChannelDepositFeedPage.class,
            PaymentChannelNetwork.class,
            PaymentChannelToken.class,
            PaymosApiException.ProblemError.class,
            Refund.class,
            RefundMode.class,
            ServerTime.class,
            SimulateDepositRequest.class,
            SimulateDepositStage.class,
            WebhookEvent.class,
            Withdrawal.class,
            WithdrawalStatus.class,
            PaymosWebhookProblem.class)
        .constructors()
        .methods()
        .fields()
        .build();
  }
}
