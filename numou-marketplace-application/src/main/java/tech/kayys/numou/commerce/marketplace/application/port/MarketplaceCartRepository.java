package tech.kayys.numou.commerce.marketplace.application.port;

import tech.kayys.numou.commerce.marketplace.domain.MarketplaceCart;
import java.util.Optional;
import java.util.UUID;

/** Tenant- and buyer-scoped cart persistence. Implementations must use optimistic locking. */
public interface MarketplaceCartRepository {
    Optional<MarketplaceCart> findByTenantBuyerAndId(String tenantId, String buyerPartyId, UUID cartId);
    MarketplaceCart save(MarketplaceCart cart);
}
