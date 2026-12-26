package tech.kayys.numou.commerce.marketplace.application;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.commerce.marketplace.application.port.*;
import tech.kayys.numou.commerce.marketplace.domain.*;

import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class MarketplaceCheckoutPreparationServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-26T00:00:00Z");

    @Test
    void validatesEveryPricingQuoteBeforeCreatingAnyInventoryReservation() {
        FakePricing pricing = new FakePricing();
        FakeInventory inventory = new FakeInventory();
        var plan = plan();
        var result = new MarketplaceCheckoutPreparationService(pricing, inventory)
                .prepare("tenant-a", "buyer-a", UUID.randomUUID(), plan, NOW);

        assertEquals(2, result.quotes().size());
        assertEquals(2, result.reservations().size());
        assertEquals(2, pricing.calls);
        assertEquals(2, inventory.reserveCalls);
        assertTrue(result.reservations().stream().allMatch(r -> "ACTIVE".equals(r.status())));
    }

    @Test
    void rejectsExpiredQuoteBeforeReservingInventory() {
        FakePricing pricing = new FakePricing();
        pricing.expireNext = true;
        FakeInventory inventory = new FakeInventory();

        assertThrows(IllegalStateException.class, () ->
                new MarketplaceCheckoutPreparationService(pricing, inventory)
                        .prepare("tenant-a", "buyer-a", UUID.randomUUID(), plan(), NOW));
        assertEquals(0, inventory.reserveCalls);
    }

    @Test
    void compensatesEarlierSellerReservationWhenLaterReservationFails() {
        FakePricing pricing = new FakePricing();
        FakeInventory inventory = new FakeInventory();
        inventory.failOnCall = 2;

        assertThrows(IllegalStateException.class, () ->
                new MarketplaceCheckoutPreparationService(pricing, inventory)
                        .prepare("tenant-a", "buyer-a", UUID.randomUUID(), plan(), NOW));
        assertEquals(2, inventory.reserveCalls);
        assertEquals(1, inventory.released.size());
    }

    @Test
    void rejectsPlanFromDifferentTrustedTenantOrBuyer() {
        FakePricing pricing = new FakePricing();
        FakeInventory inventory = new FakeInventory();
        assertThrows(SecurityException.class, () ->
                new MarketplaceCheckoutPreparationService(pricing, inventory)
                        .prepare("tenant-b", "buyer-a", UUID.randomUUID(), plan(), NOW));
        assertEquals(0, pricing.calls);
        assertEquals(0, inventory.reserveCalls);
    }

    private static CheckoutPlan plan() {
        var a = new MarketplaceCartLine(UUID.randomUUID(), "offering-a", "seller-a", "quote-a", 2);
        var b = new MarketplaceCartLine(UUID.randomUUID(), "offering-b", "seller-b", "quote-b", 1);
        return new CheckoutPlan(UUID.randomUUID(), "tenant-a", "buyer-a", List.of(
                new SellerOrderDraft(UUID.randomUUID(), "seller-a", List.of(a)),
                new SellerOrderDraft(UUID.randomUUID(), "seller-b", List.of(b))));
    }

    private static final class FakePricing implements PricingQuoteValidationPort {
        int calls;
        boolean expireNext;
        @Override public ValidatedQuote validate(QuoteValidationRequest request) {
            calls++;
            Instant expiry = expireNext ? NOW.minusSeconds(1) : NOW.plusSeconds(300);
            expireNext = false;
            return new ValidatedQuote(request.quoteId(), request.sellerPartyId(), request.offeringId(),
                    request.quantity(), "v1", expiry);
        }
    }

    private static final class FakeInventory implements InventoryReservationPort {
        int reserveCalls;
        int failOnCall = -1;
        final List<UUID> released = new ArrayList<>();
        @Override public Reservation reserve(ReservationRequest request) {
            reserveCalls++;
            if (reserveCalls == failOnCall) throw new IllegalStateException("inventory unavailable");
            return new Reservation(UUID.randomUUID(), request.tenantId(), request.sellerPartyId(),
                    "ACTIVE", NOW.plusSeconds(120));
        }
        @Override public void release(String tenantId, UUID reservationId, String idempotencyKey) {
            released.add(reservationId);
        }
    }
}
