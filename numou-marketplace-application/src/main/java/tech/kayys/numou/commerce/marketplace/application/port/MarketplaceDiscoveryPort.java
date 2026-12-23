package tech.kayys.numou.commerce.marketplace.application.port;

import tech.kayys.numou.commerce.marketplace.domain.MarketplaceDiscoveryPage;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceDiscoveryQuery;

/** Search-engine-neutral adapter. Must filter to published, visible listings within trusted tenant scope. */
public interface MarketplaceDiscoveryPort {
    MarketplaceDiscoveryPage search(String trustedTenantId, MarketplaceDiscoveryQuery query);
}
