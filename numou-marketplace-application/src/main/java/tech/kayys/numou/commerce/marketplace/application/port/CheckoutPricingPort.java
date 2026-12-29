package tech.kayys.numou.commerce.marketplace.application.port;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Authoritative immutable checkout quote boundary supplied by Pricing.
 * Implementations of the durable methods must atomically bind the complete request to the
 * tenant + buyer + attempt-scoped idempotency key and return the original quote on replay.
 * A non-null configurationRef must resolve to the exact immutable, completed configuration
 * snapshot selected for this cart line. Adapters must validate tenant, buyer, offering,
 * canonical product, and configuration status; quote results must echo the same reference.
 */
public interface CheckoutPricingPort {
    /** Legacy quote resolution retained for non-durable checkout integrations. */
    CheckoutPriceQuote resolveQuote(String tenantId, String buyerPartyId, UUID cartId,
                                    List<CheckoutPriceLineRequest> lines);

    /**
     * Durable attempt-scoped quote creation/retrieval. Production adapters must override this;
     * the default fails closed rather than wrapping unrelated price lookups in a fabricated quote.
     */
    default CheckoutPriceQuote resolveOrGetQuote(String tenantId, String buyerPartyId, UUID cartId,
            UUID checkoutAttemptId, String idempotencyKey, List<CheckoutPriceLineRequest> lines) {
        throw new UnsupportedOperationException("Pricing adapter does not support durable checkout quotes");
    }

    /** Retrieve the exact immutable quote previously persisted in seller progress. */
    default Optional<CheckoutPriceQuote> findQuote(String tenantId, String buyerPartyId, String quoteId) {
        return Optional.empty();
    }

    record CheckoutPriceLineRequest(UUID listingId, String offeringId, String sellerPartyId,
                                    String quoteId, int quantity, String configurationRef) {
        public CheckoutPriceLineRequest(UUID listingId, String offeringId, String sellerPartyId,
                                        String quoteId, int quantity) {
            this(listingId, offeringId, sellerPartyId, quoteId, quantity, null);
        }
    }

    record CheckoutPriceQuote(String quoteId, String currency, Instant validUntil,
                              List<PricedCheckoutLine> lines) {
        public CheckoutPriceQuote { lines = List.copyOf(lines); }
    }

    record PricedCheckoutLine(UUID listingId, String offeringId, String sellerPartyId,
                              String priceQuoteId, String productId, String description, BigDecimal quantity,
                              String unit, BigDecimal unitPrice, String currency, String configurationRef) {
        public PricedCheckoutLine(UUID listingId, String offeringId, String sellerPartyId,
                String priceQuoteId, String productId, String description, BigDecimal quantity,
                String unit, BigDecimal unitPrice, String currency) {
            this(listingId, offeringId, sellerPartyId, priceQuoteId, productId, description,
                    quantity, unit, unitPrice, currency, null);
        }
    }
}
