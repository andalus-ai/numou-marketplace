package tech.kayys.numou.commerce.marketplace.application.port;

import tech.kayys.numou.commerce.marketplace.domain.CheckoutPlan;

/**
 * Durable checkout-attempt boundary used by cart lifecycle orchestration.
 * Implementations must validate and persist the complete expected seller-order set before
 * returning success; partial or duplicate seller results must fail the attempt.
 */
public interface MarketplaceCheckoutAttemptPort {
    CheckoutExecutionResult checkout(CheckoutPlan plan, String idempotencyKey);
}
