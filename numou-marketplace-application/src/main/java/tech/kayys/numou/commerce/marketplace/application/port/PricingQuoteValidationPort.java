package tech.kayys.numou.commerce.marketplace.application.port;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/** Anti-corruption boundary to Numou Pricing. Marketplace never recalculates prices. */
public interface PricingQuoteValidationPort {
    ValidatedQuote validate(QuoteValidationRequest request);

    record QuoteValidationRequest(String tenantId, String buyerPartyId, String sellerPartyId,
                                  String quoteId, String offeringId, int quantity, Instant checkedAt) {
        public QuoteValidationRequest {
            tenantId = required(tenantId, "tenantId");
            buyerPartyId = required(buyerPartyId, "buyerPartyId");
            sellerPartyId = required(sellerPartyId, "sellerPartyId");
            quoteId = required(quoteId, "quoteId");
            offeringId = required(offeringId, "offeringId");
            if (quantity < 1) throw new IllegalArgumentException("quantity must be positive");
            Objects.requireNonNull(checkedAt, "checkedAt");
        }
    }

    /** Pricing-owned quote identity/version and expiry; monetary values remain in Pricing. */
    record ValidatedQuote(String quoteId, String sellerPartyId, String offeringId,
                          int quantity, String quoteVersion, Instant validUntil) {
        public ValidatedQuote {
            quoteId = required(quoteId, "quoteId");
            sellerPartyId = required(sellerPartyId, "sellerPartyId");
            offeringId = required(offeringId, "offeringId");
            quoteVersion = required(quoteVersion, "quoteVersion");
            if (quantity < 1) throw new IllegalArgumentException("quantity must be positive");
            Objects.requireNonNull(validUntil, "validUntil");
        }
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
        return value.trim();
    }
}
