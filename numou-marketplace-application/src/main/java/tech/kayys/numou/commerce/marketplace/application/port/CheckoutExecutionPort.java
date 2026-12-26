package tech.kayys.numou.commerce.marketplace.application.port;

import tech.kayys.numou.commerce.marketplace.domain.CheckoutPlan;
import java.util.UUID;

/**
 * Executes seller-scoped orders and downstream reservations.
 * Adapter contract: execution must be idempotent by tenantId + checkoutAttemptId, persist an outbox,
 * and resume/reconcile partial progress rather than creating duplicate seller orders.
 *
 * Implementations that integrate Pricing and Inventory should override the attempt-aware overload,
 * invoke MarketplaceCheckoutPreparationService with the supplied durable attempt ID, and include
 * its references in CheckoutExecutionResult. The legacy overload remains for existing adapters.
 */
public interface CheckoutExecutionPort {
    CheckoutExecutionResult execute(String tenantId, String buyerPartyId, CheckoutPlan plan);

    /**
     * Attempt-aware entry point used by durable synchronous checkout and recovery workers.
     * The default preserves source compatibility, but production adapters should override it
     * so downstream idempotency keys use the durable attempt identity rather than a process ID.
     */
    default CheckoutExecutionResult execute(String tenantId, String buyerPartyId,
                                             CheckoutPlan plan, UUID checkoutAttemptId) {
        if (checkoutAttemptId == null) throw new IllegalArgumentException("checkoutAttemptId is required");
        return execute(tenantId, buyerPartyId, plan);
    }
}
