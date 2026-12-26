package tech.kayys.numou.commerce.marketplace.contract;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tech.kayys.numou.commerce.marketplace.application.port.CheckoutPricingPort;

/** Extend this contract in each host Pricing adapter test suite. */
public abstract class CheckoutPricingContract {
    protected abstract CheckoutPricingPort pricing();

    @Test
    void returnsACompleteValidQuoteForTheRequestedLines() {
        UUID listingId = UUID.fromString("30000000-0000-0000-0000-000000000001");
        var request = new CheckoutPricingPort.CheckoutPriceLineRequest(
                listingId, "offering-contract", "seller-contract", "line-quote-contract", 2);

        var quote = pricing().resolveQuote("tenant-contract", "buyer-contract",
                UUID.fromString("10000000-0000-0000-0000-000000000001"), List.of(request));

        assertNotNull(quote, "Pricing must return a quote");
        assertNotNull(quote.quoteId());
        assertFalse(quote.quoteId().isBlank());
        assertNotNull(quote.currency());
        assertTrue(quote.currency().matches("[A-Z]{3}"));
        assertNotNull(quote.validUntil());
        assertTrue(quote.validUntil().isAfter(Instant.now()), "quote must be valid when returned");
        assertNotNull(quote.lines());
        assertEquals(1, quote.lines().size());
        var line = quote.lines().get(0);
        assertEquals(request.listingId(), line.listingId());
        assertEquals(request.offeringId(), line.offeringId());
        assertEquals(request.sellerPartyId(), line.sellerPartyId());
        assertEquals(request.quoteId(), line.priceQuoteId());
        assertEquals(2, line.quantity().intValueExact());
        assertEquals(quote.currency(), line.currency());
        assertNotNull(line.unitPrice());
        assertTrue(line.unitPrice().signum() >= 0);
        assertNotNull(line.productId());
        assertFalse(line.productId().isBlank());
        assertNotNull(line.description());
        assertFalse(line.description().isBlank());
        assertNotNull(line.unit());
        assertFalse(line.unit().isBlank());
    }
}
