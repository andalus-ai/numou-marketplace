package tech.kayys.numou.commerce.marketplace.application.port;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Authoritative quote validation and immutable line-price snapshot supplied by Pricing. */
public interface CheckoutPricingPort {
    CheckoutPriceQuote resolveQuote(String tenantId, String buyerPartyId, UUID cartId,
                                    List<CheckoutPriceLineRequest> lines);

    record CheckoutPriceLineRequest(UUID listingId, String offeringId, String sellerPartyId,
                                    String quoteId, int quantity) { }

    record CheckoutPriceQuote(String quoteId, String currency, Instant validUntil,
                              List<PricedCheckoutLine> lines) {
        public CheckoutPriceQuote { lines = List.copyOf(lines); }
    }

    record PricedCheckoutLine(UUID listingId, String offeringId, String sellerPartyId,
                              String priceQuoteId, String productId, String description, BigDecimal quantity,
                              String unit, BigDecimal unitPrice, String currency) { }
}
