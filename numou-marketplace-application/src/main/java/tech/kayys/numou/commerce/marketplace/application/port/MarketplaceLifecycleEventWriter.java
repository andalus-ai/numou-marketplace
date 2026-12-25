package tech.kayys.numou.commerce.marketplace.application.port;

import tech.kayys.numou.commerce.marketplace.domain.MarketplaceListing;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceStorefront;
import java.time.Instant;

/** Persistence port for aggregate lifecycle changes that must emit integration events atomically. */
public interface MarketplaceLifecycleEventWriter {
    MarketplaceListing saveListing(MarketplaceListing changed, Instant expectedUpdatedAt, String eventType);
    MarketplaceStorefront saveStorefront(MarketplaceStorefront changed, Instant expectedUpdatedAt, String eventType);
}
