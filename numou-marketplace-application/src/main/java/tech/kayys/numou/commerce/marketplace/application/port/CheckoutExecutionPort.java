package tech.kayys.numou.commerce.marketplace.application.port;

import tech.kayys.numou.commerce.marketplace.domain.CheckoutPlan;
import java.util.UUID;

/** Executes seller-scoped orders and downstream reservations. */
public interface CheckoutExecutionPort {
    CheckoutExecutionResult execute(String tenantId, String buyerPartyId, CheckoutPlan plan);

    /**
     * Compatibility entry point for durable attempts. New adapters should override the
     * lease-token overload so every checkpoint write is fenced by the worker's current lease.
     */
    default CheckoutExecutionResult execute(String tenantId, String buyerPartyId,
                                             CheckoutPlan plan, UUID checkoutAttemptId) {
        if (checkoutAttemptId == null) throw new IllegalArgumentException("checkoutAttemptId is required");
        return execute(tenantId, buyerPartyId, plan);
    }

    /**
     * Attempt-aware, lease-fenced execution contract. The token is ephemeral authority and
     * must never be persisted or sent to downstream capabilities.
     */
    default CheckoutExecutionResult execute(String tenantId, String buyerPartyId,
                                             CheckoutPlan plan, UUID checkoutAttemptId,
                                             UUID leaseToken) {
        if (leaseToken == null) throw new IllegalArgumentException("leaseToken is required");
        return execute(tenantId, buyerPartyId, plan, checkoutAttemptId);
    }
}
