package tech.kayys.numou.commerce.marketplace.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * A buyer's selection references canonical listing, offering, seller, and pricing quote.
 * Configuration is an opaque reference to an immutable, completed snapshot owned by the
 * Configuration capability (never a mutable draft ID); Marketplace stores only the
 * reference, never a duplicate option/specification aggregate.
 */
public record MarketplaceCartLine(
        UUID listingId,
        String offeringId,
        String sellerPartyId,
        String priceQuoteId,
        int quantity,
        String configurationRef) {

    /** Backwards-compatible constructor for simple/non-configurable offerings. */
    public MarketplaceCartLine(UUID listingId, String offeringId, String sellerPartyId,
                               String priceQuoteId, int quantity) {
        this(listingId, offeringId, sellerPartyId, priceQuoteId, quantity, null);
    }

    public MarketplaceCartLine {
        Objects.requireNonNull(listingId, "listingId is required");
        offeringId = required(offeringId, "offeringId");
        sellerPartyId = required(sellerPartyId, "sellerPartyId");
        priceQuoteId = required(priceQuoteId, "priceQuoteId");
        if (quantity < 1) throw new IllegalArgumentException("quantity must be positive");
        configurationRef = optional(configurationRef, "configurationRef");
    }

    public MarketplaceCartLine withQuantity(int nextQuantity) {
        return new MarketplaceCartLine(listingId, offeringId, sellerPartyId, priceQuoteId,
                nextQuantity, configurationRef);
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
        return value.trim();
    }

    private static String optional(String value, String name) {
        if (value == null) return null;
        if (value.isBlank()) throw new IllegalArgumentException(name + " cannot be blank");
        String normalized = value.trim();
        if (normalized.length() > 200) throw new IllegalArgumentException(name + " cannot exceed 200 characters");
        return normalized;
    }
}
