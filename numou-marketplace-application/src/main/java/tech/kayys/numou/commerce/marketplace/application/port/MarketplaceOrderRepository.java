package tech.kayys.numou.commerce.marketplace.application.port;

import tech.kayys.numou.commerce.marketplace.domain.MarketplaceOrder;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceOrderStatus;
import java.util.Optional;
import java.util.UUID;

/** Tenant-scoped order persistence and atomic idempotent creation contract. */
public interface MarketplaceOrderRepository extends IdempotentMarketplaceOrderRepository {
    void create(MarketplaceOrder order);
    Optional<MarketplaceOrder> findByTenantAndId(String tenantId, UUID orderId);
    boolean replaceIfCurrentStatus(String tenantId, UUID orderId,
                                   MarketplaceOrderStatus expectedStatus, MarketplaceOrder replacement);
}
