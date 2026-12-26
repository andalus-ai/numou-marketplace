package tech.kayys.numou.commerce.marketplace.application.port;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Durable-reference payload for pricing validations and inventory reservations. */
public record CheckoutPreparationResult(List<ValidatedQuoteReference> quotes,
                                         List<InventoryReservationReference> reservations) {
    public CheckoutPreparationResult {
        quotes = List.copyOf(Objects.requireNonNull(quotes, "quotes"));
        reservations = List.copyOf(Objects.requireNonNull(reservations, "reservations"));
        if (quotes.isEmpty() || reservations.isEmpty())
            throw new IllegalArgumentException("prepared checkout requires quotes and reservations");
    }

    public record ValidatedQuoteReference(String quoteId, String sellerPartyId, String offeringId,
                                          int quantity, String quoteVersion, Instant validUntil) {
        public ValidatedQuoteReference {
            quoteId = required(quoteId, "quoteId");
            sellerPartyId = required(sellerPartyId, "sellerPartyId");
            offeringId = required(offeringId, "offeringId");
            quoteVersion = required(quoteVersion, "quoteVersion");
            if (quantity < 1) throw new IllegalArgumentException("quantity must be positive");
            Objects.requireNonNull(validUntil, "validUntil");
        }
    }

    public record InventoryReservationReference(UUID reservationId, String sellerPartyId,
                                                 String status, Instant expiresAt) {
        public InventoryReservationReference {
            Objects.requireNonNull(reservationId, "reservationId");
            sellerPartyId = required(sellerPartyId, "sellerPartyId");
            status = required(status, "status");
            Objects.requireNonNull(expiresAt, "expiresAt");
        }
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
        return value.trim();
    }
}
