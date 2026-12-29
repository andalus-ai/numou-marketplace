package tech.kayys.numou.commerce.marketplace.application.port;

import tech.kayys.numou.commerce.marketplace.domain.MarketplaceCart;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Tenant- and buyer-scoped cart persistence.
 * Null expectedUpdatedAt is reserved for insert; updates must compare the prior updatedAt
 * value and atomically replace the cart header and line snapshot.
 */
public interface MarketplaceCartRepository {
    Optional<MarketplaceCart> findByTenantBuyerAndId(String tenantId, String buyerPartyId, UUID cartId);

    MarketplaceCart save(MarketplaceCart cart, Instant expectedUpdatedAt);

    /** Insert-only convenience; existing carts are never silently overwritten. */
    default MarketplaceCart save(MarketplaceCart cart) {
        return save(cart, null);
    }
}
