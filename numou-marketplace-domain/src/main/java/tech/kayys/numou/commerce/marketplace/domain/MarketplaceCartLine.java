package tech.kayys.numou.commerce.marketplace.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * A buyer's selection references canonical listing, offering, seller, and pricing quote.
 * Price calculation and inventory availability remain owned by their respective capabilities.
 */
public record MarketplaceCartLine(
        UUID listingId,
        String offeringId,
        String sellerPartyId,
        String priceQuoteId,
        int quantity) {

    public MarketplaceCartLine {
        Objects.requireNonNull(listingId, "listingId is required");
        offeringId = required(offeringId, "offeringId");
        sellerPartyId = required(sellerPartyId, "sellerPartyId");
        priceQuoteId = required(priceQuoteId, "priceQuoteId");
        if (quantity < 1) throw new IllegalArgumentException("quantity must be positive");
    }

    public MarketplaceCartLine withQuantity(int nextQuantity) {
        return new MarketplaceCartLine(listingId, offeringId, sellerPartyId, priceQuoteId, nextQuantity);
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
        return value.trim();
    }
}
