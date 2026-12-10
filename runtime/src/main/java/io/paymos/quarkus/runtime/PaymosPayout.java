package io.paymos.quarkus.runtime;

import jakarta.enterprise.util.AnnotationLiteral;
import jakarta.inject.Qualifier;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * CDI qualifier selecting the Payout-scoped {@link io.paymos.PaymosClient} configured via {@code
 * paymos.payout.api-key} and {@code paymos.payout.api-secret} ({@code rk_live_*} / {@code
 * rk_test_*}).
 *
 * <p>The default unqualified {@link io.paymos.PaymosClient} bean uses the Payment-scoped
 * credentials configured via {@code paymos.api-key} and {@code paymos.api-secret}.
 */
@Qualifier
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.FIELD, ElementType.PARAMETER, ElementType.TYPE})
public @interface PaymosPayout {

  /** Reusable {@link AnnotationLiteral} for programmatic CDI lookup. */
  final class Literal extends AnnotationLiteral<PaymosPayout> implements PaymosPayout {
    private static final long serialVersionUID = 1L;

    /** Shared singleton instance of the {@link PaymosPayout} qualifier literal. */
    public static final Literal INSTANCE = new Literal();

    private Literal() {}
  }
}
