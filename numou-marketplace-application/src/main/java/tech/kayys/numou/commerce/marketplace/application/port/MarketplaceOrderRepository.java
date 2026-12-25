package tech.kayys.numou.commerce.marketplace.application.port;

import tech.kayys.numou.commerce.marketplace.domain.MarketplaceOrder;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceOrderStatus;
import java.util.Optional;
import java.util.UUID;

/** Tenant-scoped persistence port; transitions must be atomic database compare-and-set operations. */
public interface MarketplaceOrderRepository {
 void create(MarketplaceOrder order);
 Optional<MarketplaceOrder> findByTenantAndId(String tenantId,UUID orderId);
 boolean replaceIfCurrentStatus(String tenantId,UUID orderId,MarketplaceOrderStatus expectedStatus,MarketplaceOrder replacement);
}
