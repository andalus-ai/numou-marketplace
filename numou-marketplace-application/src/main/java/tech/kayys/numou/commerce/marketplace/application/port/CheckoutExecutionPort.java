package tech.kayys.numou.commerce.marketplace.application.port;

import tech.kayys.numou.commerce.marketplace.domain.CheckoutPlan;
import java.util.List;

/**
 * Executes seller-scoped orders and downstream reservations.
 * Adapter contract: execution must be idempotent by tenantId + cartId, persist an outbox,
 * and resume/reconcile partial progress rather than creating duplicate seller orders.
 */
public interface CheckoutExecutionPort {
    CheckoutExecutionResult execute(String tenantId, String buyerPartyId, CheckoutPlan plan);
}
