package tech.kayys.numou.commerce.marketplace.application;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tech.kayys.numou.commerce.marketplace.application.port.*;
import tech.kayys.numou.commerce.marketplace.domain.*;

class MarketplaceCheckoutExecutionCoordinatorTest {
    private static final Instant NOW = Instant.parse("2026-12-25T00:00:00Z");

    @Test
    void revalidatesPricesReservesEachSellerAndCreatesSellerScopedOrders() {
        UUID listingA = UUID.randomUUID();
        UUID listingB = UUID.randomUUID();
        CheckoutPlan plan = plan(listingA, listingB);
        List<String> calls = new ArrayList<>();

        CheckoutPricingPort pricing = (tenant, buyer, cart, lines) -> {
            calls.add("pricing");
            assertEquals(2, lines.size());
            return new CheckoutPricingPort.CheckoutPriceQuote("quote-batch", "IDR",
                    NOW.plusSeconds(60), List.of(
                    priced(listingA, "seller-a", "quote-a", 1),
                    priced(listingB, "seller-b", "quote-b", 2)));
        };
        CheckoutInventoryReservationPort inventory = request -> {
            calls.add("reserve:" + request.sellerPartyId());
            assertEquals(1, request.lines().size());
            assertTrue(request.lines().getFirst().productId().startsWith("product-"));
            assertEquals("EA", request.lines().getFirst().unit());
            return new CheckoutInventoryReservationPort.Reservation(
                    "reservation-" + request.sellerPartyId(), "RESERVED", NOW.plusSeconds(300));
        };
        CheckoutSellerOrderPort orders = command -> {
            calls.add("order:" + command.sellerPartyId());
            assertEquals("IDR", command.currency());
            assertEquals(1, command.lines().size());
            return new CheckoutExecutionResult.SellerOrderReference(
                    command.sellerOrderId(), command.sellerPartyId(), "external-" + command.sellerPartyId());
        };

        CheckoutExecutionResult result = new MarketplaceCheckoutExecutionCoordinator(
                pricing, inventory, orders, Clock.fixed(NOW, ZoneOffset.UTC))
                .execute("tenant-a", "buyer-a", plan);

        assertEquals(2, result.sellerOrders().size());
        assertEquals(List.of("pricing", "reserve:seller-a", "reserve:seller-b",
                "order:seller-a", "order:seller-b"), calls);
    }

    @Test
    void retriesPartialReservationWithStableKeysBeforeCreatingAnyOrders() {
        UUID listingA = UUID.randomUUID();
        UUID listingB = UUID.randomUUID();
        CheckoutPlan plan = plan(listingA, listingB);
        List<String> reservationKeys = new ArrayList<>();
        List<String> createdOrders = new ArrayList<>();
        int[] sellerBCalls = {0};

        CheckoutPricingPort pricing = (tenant, buyer, cart, lines) ->
                new CheckoutPricingPort.CheckoutPriceQuote("quote-batch", "IDR",
                        NOW.plusSeconds(60), List.of(
                        priced(listingA, "seller-a", "quote-a", 1),
                        priced(listingB, "seller-b", "quote-b", 2)));
        CheckoutInventoryReservationPort inventory = request -> {
            reservationKeys.add(request.sellerPartyId() + ":" + request.idempotencyKey());
            if ("seller-b".equals(request.sellerPartyId()) && sellerBCalls[0]++ == 0)
                throw new IllegalStateException("temporary Inventory failure");
            return new CheckoutInventoryReservationPort.Reservation(
                    "reservation-" + request.sellerPartyId(), "RESERVED", NOW.plusSeconds(300));
        };
        CheckoutSellerOrderPort orders = command -> {
            createdOrders.add(command.sellerPartyId());
            return new CheckoutExecutionResult.SellerOrderReference(
                    command.sellerOrderId(), command.sellerPartyId(), "external-" + command.sellerPartyId());
        };
        MarketplaceCheckoutExecutionCoordinator coordinator = new MarketplaceCheckoutExecutionCoordinator(
                pricing, inventory, orders, Clock.fixed(NOW, ZoneOffset.UTC));

        assertThrows(IllegalStateException.class,
                () -> coordinator.execute("tenant-a", "buyer-a", plan));
        assertTrue(createdOrders.isEmpty(), "no seller order may be created after partial reservation failure");

        CheckoutExecutionResult retried = coordinator.execute("tenant-a", "buyer-a", plan);

        assertEquals(2, retried.sellerOrders().size());
        assertEquals(List.of("seller-a", "seller-b", "seller-a", "seller-b"),
                reservationKeys.stream().map(key -> key.substring(0, key.indexOf(':'))).toList());
        assertEquals(reservationKeys.get(0), reservationKeys.get(2),
                "retry must reuse seller A's reservation idempotency key");
        assertEquals(reservationKeys.get(1), reservationKeys.get(3),
                "retry must reuse seller B's reservation idempotency key");
        assertEquals(List.of("seller-a", "seller-b"), createdOrders);
    }

    @Test
    void retriesPartialSellerOrderCreationWithStableOrderAndReservationReferences() {
        UUID listingA = UUID.randomUUID();
        UUID listingB = UUID.randomUUID();
        CheckoutPlan plan = plan(listingA, listingB);
        List<CheckoutSellerOrderPort.SellerOrderCommand> commands = new ArrayList<>();
        java.util.Map<String, CheckoutExecutionResult.SellerOrderReference> persisted = new java.util.HashMap<>();
        int[] sellerBCalls = {0};

        CheckoutPricingPort pricing = (tenant, buyer, cart, lines) ->
                new CheckoutPricingPort.CheckoutPriceQuote("quote-batch", "IDR",
                        NOW.plusSeconds(60), List.of(
                        priced(listingA, "seller-a", "quote-a", 1),
                        priced(listingB, "seller-b", "quote-b", 2)));
        CheckoutInventoryReservationPort inventory = request ->
                new CheckoutInventoryReservationPort.Reservation(
                        "reservation-" + request.sellerPartyId(), "RESERVED", NOW.plusSeconds(300));
        CheckoutSellerOrderPort orders = command -> {
            commands.add(command);
            CheckoutExecutionResult.SellerOrderReference existing = persisted.get(command.idempotencyKey());
            if (existing != null) return existing;
            if ("seller-b".equals(command.sellerPartyId()) && sellerBCalls[0]++ == 0)
                throw new IllegalStateException("temporary Order capability failure");
            CheckoutExecutionResult.SellerOrderReference created =
                    new CheckoutExecutionResult.SellerOrderReference(command.sellerOrderId(),
                            command.sellerPartyId(), "external-" + command.sellerPartyId());
            persisted.put(command.idempotencyKey(), created);
            return created;
        };
        MarketplaceCheckoutExecutionCoordinator coordinator = new MarketplaceCheckoutExecutionCoordinator(
                pricing, inventory, orders, Clock.fixed(NOW, ZoneOffset.UTC));

        assertThrows(IllegalStateException.class,
                () -> coordinator.execute("tenant-a", "buyer-a", plan));
        assertEquals(1, persisted.size(), "seller A's authoritative order must survive the partial failure");

        CheckoutExecutionResult retried = coordinator.execute("tenant-a", "buyer-a", plan);

        assertEquals(2, retried.sellerOrders().size());
        assertEquals(4, commands.size(), "both seller commands are attempted on the first run and retried with stable idempotency keys");
        CheckoutSellerOrderPort.SellerOrderCommand firstA = commands.get(0);
        CheckoutSellerOrderPort.SellerOrderCommand retryA = commands.get(2);
        assertEquals(firstA.idempotencyKey(), retryA.idempotencyKey());
        assertEquals(firstA.sellerOrderId(), retryA.sellerOrderId());
        assertEquals(firstA.inventoryReservationId(), retryA.inventoryReservationId());
        assertEquals(firstA.pricingQuoteId(), retryA.pricingQuoteId());
        assertEquals(firstA.lines(), retryA.lines());
        assertEquals("quote-batch", retryA.pricingQuoteId());
        assertEquals("reservation-seller-a", retryA.inventoryReservationId());
        assertEquals(2, persisted.size(), "same idempotency key must not create a duplicate seller A order");
    }

    @Test
    void rejectsChangedQuoteBeforeReservingInventory() {
        UUID listing = UUID.randomUUID();
        CheckoutPlan plan = plan(listing, null);
        CheckoutPricingPort pricing = (tenant, buyer, cart, lines) ->
                new CheckoutPricingPort.CheckoutPriceQuote("quote-batch", "IDR",
                        NOW.plusSeconds(60), List.of(priced(listing, "seller-a", "stale-quote", 1)));
        CheckoutInventoryReservationPort inventory = request -> {
            fail("Inventory must not be called for a mismatched quote");
            return null;
        };
        CheckoutSellerOrderPort orders = command -> {
            fail("Orders must not be created for a mismatched quote");
            return null;
        };

        assertThrows(IllegalStateException.class, () -> new MarketplaceCheckoutExecutionCoordinator(
                pricing, inventory, orders, Clock.fixed(NOW, ZoneOffset.UTC))
                .execute("tenant-a", "buyer-a", plan));
    }

    @Test
    void rejectsExpiredReservationBeforeCreatingAnySellerOrder() {
        UUID listing = UUID.randomUUID();
        CheckoutPlan plan = plan(listing, null);
        CheckoutPricingPort pricing = (tenant, buyer, cart, lines) ->
                new CheckoutPricingPort.CheckoutPriceQuote("quote-batch", "IDR",
                        NOW.plusSeconds(60), List.of(priced(listing, "seller-a", "quote-a", 1)));
        CheckoutInventoryReservationPort inventory = request ->
                new CheckoutInventoryReservationPort.Reservation(
                        "reservation-expired", "RESERVED", NOW);
        CheckoutSellerOrderPort orders = command -> {
            fail("Orders must not be created with an expired reservation");
            return null;
        };

        assertThrows(IllegalStateException.class, () -> new MarketplaceCheckoutExecutionCoordinator(
                pricing, inventory, orders, Clock.fixed(NOW, ZoneOffset.UTC))
                .execute("tenant-a", "buyer-a", plan));
    }

    private static CheckoutPlan plan(UUID listingA, UUID listingB) {
        List<MarketplaceCartLine> lines = new ArrayList<>();
        lines.add(new MarketplaceCartLine(listingA, "offering-a", "seller-a", "quote-a", 1));
        if (listingB != null)
            lines.add(new MarketplaceCartLine(listingB, "offering-b", "seller-b", "quote-b", 2));
        UUID cartId = UUID.randomUUID();
        List<SellerOrderDraft> sellerOrders = lines.stream()
                .map(line -> new SellerOrderDraft(UUID.randomUUID(), line.sellerPartyId(), List.of(line)))
                .toList();
        return new CheckoutPlan(cartId, "tenant-a", "buyer-a", sellerOrders);
    }

    private static CheckoutPricingPort.PricedCheckoutLine priced(
            UUID listing, String seller, String quoteId, int quantity) {
        String suffix = seller.substring("seller-".length());
        return new CheckoutPricingPort.PricedCheckoutLine(listing, "offering-" + suffix,
                seller, quoteId, "product-" + suffix, "Item " + suffix,
                BigDecimal.valueOf(quantity), "EA", new BigDecimal("1250.00"), "IDR");
    }
}
