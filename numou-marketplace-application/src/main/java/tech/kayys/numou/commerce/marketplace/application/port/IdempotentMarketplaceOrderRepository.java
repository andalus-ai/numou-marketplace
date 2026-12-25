package tech.kayys.numou.commerce.marketplace.application.port;

import tech.kayys.numou.commerce.marketplace.domain.MarketplaceOrder;

/** Atomically claims a tenant-scoped key and persists or returns its order. */
public interface IdempotentMarketplaceOrderRepository {
    MarketplaceOrder createOrGet(String tenantId, String idempotencyKey,
                                 String requestFingerprint, MarketplaceOrder proposedOrder);
}
