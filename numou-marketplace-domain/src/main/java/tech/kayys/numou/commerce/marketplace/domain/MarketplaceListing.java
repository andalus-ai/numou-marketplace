package tech.kayys.numou.commerce.marketplace.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Seller listing referencing canonical Offering and Pricing data. */
public record MarketplaceListing(UUID id, String tenantId, String sellerPartyId,
        String offeringId, String priceBookId, String title, String description,
        MarketplaceListingStatus status, Instant createdAt, Instant updatedAt) {
    public MarketplaceListing {
        Objects.requireNonNull(id, "id is required");
        tenantId = required(tenantId, "tenantId");
        sellerPartyId = required(sellerPartyId, "sellerPartyId");
        offeringId = required(offeringId, "offeringId");
        priceBookId = required(priceBookId, "priceBookId");
        title = required(title, "title");
        description = required(description, "description");
        Objects.requireNonNull(status, "status is required");
        Objects.requireNonNull(createdAt, "createdAt is required");
        Objects.requireNonNull(updatedAt, "updatedAt is required");
        if (updatedAt.isBefore(createdAt)) throw new IllegalArgumentException("updatedAt cannot precede createdAt");
    }
    public MarketplaceListing publish(Instant now) {
        if (status != MarketplaceListingStatus.DRAFT && status != MarketplaceListingStatus.PAUSED)
            throw new IllegalStateException("Listing cannot be published from " + status);
        return revise(MarketplaceListingStatus.PUBLISHED, now);
    }
    public MarketplaceListing pause(Instant now) {
        if (status != MarketplaceListingStatus.PUBLISHED) throw new IllegalStateException("Only published listings can be paused");
        return revise(MarketplaceListingStatus.PAUSED, now);
    }
    public MarketplaceListing archive(Instant now) {
        if (status == MarketplaceListingStatus.ARCHIVED) throw new IllegalStateException("Listing is already archived");
        return revise(MarketplaceListingStatus.ARCHIVED, now);
    }
    private MarketplaceListing revise(MarketplaceListingStatus next, Instant now) {
        Objects.requireNonNull(now, "now is required");
        if (now.isBefore(updatedAt)) throw new IllegalArgumentException("Transition time cannot precede updatedAt");
        return new MarketplaceListing(id, tenantId, sellerPartyId, offeringId, priceBookId, title, description, next, createdAt, now);
    }
    private static String required(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
        return value.trim();
    }
}
