package tech.kayys.numou.commerce.marketplace.application;

import tech.kayys.numou.commerce.marketplace.application.port.*;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceListing;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Tenant-scoped listing use cases with seller authorization before writes. */
public final class MarketplaceListingApplicationService {
    private final MarketplaceListingRepository listings;
    private final MarketplaceTenantContext tenantContext;
    private final MarketplaceActorContext actorContext;
    private final SellerListingAuthorization authorization;
    public MarketplaceListingApplicationService(MarketplaceListingRepository listings,
            MarketplaceTenantContext tenantContext, MarketplaceActorContext actorContext,
            SellerListingAuthorization authorization) {
        this.listings = Objects.requireNonNull(listings);
        this.tenantContext = Objects.requireNonNull(tenantContext);
        this.actorContext = Objects.requireNonNull(actorContext);
        this.authorization = Objects.requireNonNull(authorization);
    }
    public MarketplaceListing publish(UUID id, Instant now) { return transition(id, now, Action.PUBLISH); }
    public MarketplaceListing pause(UUID id, Instant now) { return transition(id, now, Action.PAUSE); }
    public MarketplaceListing archive(UUID id, Instant now) { return transition(id, now, Action.ARCHIVE); }
    private MarketplaceListing transition(UUID id, Instant now, Action action) {
        Objects.requireNonNull(id, "listingId"); Objects.requireNonNull(now, "now");
        String tenant = tenantContext.requiredTenantId();
        String actor = actorContext.requiredActorPartyId();
        MarketplaceListing current = listings.findByTenantAndId(tenant, id)
                .orElseThrow(() -> new IllegalArgumentException("Listing not found"));
        authorization.requireCanManageListing(tenant, actor, current.sellerPartyId());
        MarketplaceListing changed = switch (action) {
            case PUBLISH -> current.publish(now);
            case PAUSE -> current.pause(now);
            case ARCHIVE -> current.archive(now);
        };
        return listings.save(changed);
    }
    private enum Action { PUBLISH, PAUSE, ARCHIVE }
}
