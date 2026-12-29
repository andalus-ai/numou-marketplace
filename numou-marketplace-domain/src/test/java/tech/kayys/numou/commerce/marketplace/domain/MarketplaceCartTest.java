package tech.kayys.numou.commerce.marketplace.domain;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MarketplaceCartTest {
    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
    private MarketplaceCart cart() {
        return new MarketplaceCart(UUID.randomUUID(), "tenant-a", "buyer-a", List.of(),
                MarketplaceCartStatus.ACTIVE, T0, T0);
    }
    private MarketplaceCartLine line(String seller, String quote) {
        return new MarketplaceCartLine(UUID.randomUUID(), "offering-" + seller, seller, quote, 1);
    }

    @Test void mergesSameListingOnlyWhenQuoteMatches() {
        MarketplaceCartLine first = line("seller-a", "quote-1");
        MarketplaceCart cart = cart().addLine(first, T0.plusSeconds(1))
                .addLine(new MarketplaceCartLine(first.listingId(), first.offeringId(), first.sellerPartyId(), first.priceQuoteId(), 2), T0.plusSeconds(2));
        assertEquals(3, cart.lines().getFirst().quantity());
        assertThrows(IllegalArgumentException.class, () -> cart.addLine(
                new MarketplaceCartLine(first.listingId(), first.offeringId(), first.sellerPartyId(), "quote-2", 1), T0.plusSeconds(3)));
        assertThrows(IllegalArgumentException.class, () -> cart.addLine(
                new MarketplaceCartLine(first.listingId(), first.offeringId(), "seller-b", first.priceQuoteId(), 1), T0.plusSeconds(3)));
    }

    @Test void configurationReferenceIsImmutableDuringMergeAndExplicitlyReplaceable() {
        UUID listing = UUID.randomUUID();
        MarketplaceCartLine configured = new MarketplaceCartLine(
                listing, "offering-a", "seller-a", "quote-config-1", 1, "configuration-1");
        MarketplaceCart cart = cart().addLine(configured, T0.plusSeconds(1));

        assertEquals("configuration-1", cart.changeQuantity(listing, 3, T0.plusSeconds(2))
                .lines().getFirst().configurationRef());
        assertThrows(IllegalArgumentException.class, () -> cart.addLine(
                new MarketplaceCartLine(listing, "offering-a", "seller-a",
                        "quote-config-1", 1, "configuration-2"), T0.plusSeconds(3)));
        assertThrows(IllegalArgumentException.class, () -> cart.replaceLine(
                new MarketplaceCartLine(listing, "offering-a", "seller-a",
                        "quote-config-1", 2, "configuration-2"), T0.plusSeconds(3)));

        MarketplaceCart refreshed = cart.replaceLine(new MarketplaceCartLine(
                listing, "offering-a", "seller-a", "quote-config-2", 2, "configuration-2"),
                T0.plusSeconds(4));
        assertEquals("configuration-2", refreshed.lines().getFirst().configurationRef());
        assertEquals("quote-config-2", refreshed.lines().getFirst().priceQuoteId());
        assertThrows(IllegalArgumentException.class, () -> refreshed.replaceLine(
                new MarketplaceCartLine(listing, "different-offering", "seller-a",
                        "quote-config-3", 2, "configuration-3"), T0.plusSeconds(5)));
    }

    @Test void decomposesMultiSellerCartIntoSellerScopedOrders() {
        MarketplaceCart cart = cart().addLine(line("seller-b", "quote-b"), T0.plusSeconds(1))
                .addLine(line("seller-a", "quote-a"), T0.plusSeconds(2))
                .addLine(line("seller-a", "quote-a"), T0.plusSeconds(3))
                .beginCheckout(T0.plusSeconds(4));
        CheckoutPlan plan = cart.createCheckoutPlan(seller -> UUID.nameUUIDFromBytes(seller.getBytes()));
        assertEquals(2, plan.sellerOrders().size());
        assertEquals("seller-a", plan.sellerOrders().getFirst().sellerPartyId());
        assertEquals("seller-b", plan.sellerOrders().getLast().sellerPartyId());
        assertTrue(plan.sellerOrders().stream().allMatch(order ->
                order.lines().stream().allMatch(line -> line.sellerPartyId().equals(order.sellerPartyId()))));
    }

    @Test void cartCannotMutateAfterCheckoutStarts() {
        MarketplaceCart cart = cart().addLine(line("seller-a", "quote-a"), T0.plusSeconds(1))
                .beginCheckout(T0.plusSeconds(2));
        assertThrows(IllegalStateException.class, () -> cart.removeLine(cart.lines().getFirst().listingId(), T0.plusSeconds(3)));
        assertEquals(MarketplaceCartStatus.CHECKED_OUT, cart.completeCheckout(T0.plusSeconds(3)).status());
    }

    @Test void rejectsEmptyCheckoutAndBackdatedMutation() {
        assertThrows(IllegalStateException.class, () -> cart().beginCheckout(T0.plusSeconds(1)));
        assertThrows(IllegalArgumentException.class, () -> cart().addLine(line("seller-a", "q"), T0.minusSeconds(1)));
    }
}
