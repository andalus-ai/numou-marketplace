package tech.kayys.numou.commerce.marketplace.application.port;

import tech.kayys.numou.commerce.marketplace.domain.CheckoutPlan;

/** Durable checkout-attempt boundary used by cart lifecycle orchestration. */
public interface MarketplaceCheckoutAttemptPort {
    CheckoutExecutionResult checkout(CheckoutPlan plan, String idempotencyKey);
}
