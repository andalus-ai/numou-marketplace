package tech.kayys.numou.commerce.marketplace.application;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.commerce.marketplace.application.port.*;
import tech.kayys.numou.commerce.marketplace.domain.*;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class MarketplaceCheckoutDurableExecutionTest {
    private static final Instant NOW = Instant.parse("2026-12-29T10:00:00Z");
    private static final UUID ATTEMPT = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID LEASE = UUID.fromString("00000000-0000-0000-0000-000000000202");

    @Test
    void retryResumesFromPersistedReservationWithoutCallingInventoryAgain() {
        UUID listing = UUID.randomUUID();
        CheckoutPlan plan = plan(listing);
        InMemoryProgress progress = new InMemoryProgress();
        List<String> inventoryKeys = new ArrayList<>();
        List<String> orderKeys = new ArrayList<>();
        Map<String, CheckoutExecutionResult.SellerOrderReference> persistedOrders = new HashMap<>();
        int[] orderCalls = {0};
        CheckoutPricingPort pricing = pricing();
        CheckoutInventoryReservationPort inventory = request -> {
            inventoryKeys.add(request.idempotencyKey());
            assertEquals("product-a", request.lines().getFirst().productId());
            assertEquals("EA", request.lines().getFirst().unit());
            return new CheckoutInventoryReservationPort.Reservation(
                    "reservation-stable", "RESERVED", NOW.plusSeconds(300));
        };
        CheckoutSellerOrderPort orders = command -> {
            orderKeys.add(command.idempotencyKey());
            CheckoutExecutionResult.SellerOrderReference existing = persistedOrders.get(command.idempotencyKey());
            if (existing != null) return existing;
            if (orderCalls[0]++ == 0) throw new IllegalStateException("simulate crash after reservation checkpoint");
            var created = new CheckoutExecutionResult.SellerOrderReference(
                    command.sellerOrderId(), command.sellerPartyId(), "external-order");
            persistedOrders.put(command.idempotencyKey(), created);
            return created;
        };
        MarketplaceCheckoutExecutionCoordinator coordinator = coordinator(pricing, inventory, orders, progress);

        assertThrows(IllegalStateException.class,
                () -> coordinator.execute("tenant-a", "buyer-a", plan, ATTEMPT, LEASE));
        var afterFailure = progress.findByAttempt("tenant-a", ATTEMPT).getFirst();
        assertEquals(CheckoutSellerProgressStatus.RESERVED, afterFailure.status());
        assertEquals("reservation-stable", afterFailure.inventoryReservationId());

        CheckoutExecutionResult result =
                coordinator.execute("tenant-a", "buyer-a", plan, ATTEMPT, LEASE);

        assertEquals(1, result.sellerOrders().size());
        assertEquals(1, inventoryKeys.size(), "persisted reservation checkpoint must skip Inventory on retry");
        assertEquals(2, orderKeys.size(), "order create-or-get must be retried to recover its authoritative reference");
        assertEquals(orderKeys.get(0), orderKeys.get(1));
        assertEquals(CheckoutSellerProgressStatus.ORDER_CREATED,
                progress.findByAttempt("tenant-a", ATTEMPT).getFirst().status());
    }

    @Test
    void retriesAmbiguousOrderSuccessWithoutCreatingADuplicate() {
        UUID listing = UUID.randomUUID();
        CheckoutPlan plan = plan(listing);
        InMemoryProgress progress = new InMemoryProgress();
        progress.rejectOrderCreatedOnce = true;
        Map<String, CheckoutExecutionResult.SellerOrderReference> persistedOrders = new HashMap<>();
        List<String> orderKeys = new ArrayList<>();
        CheckoutSellerOrderPort orders = command -> {
            orderKeys.add(command.idempotencyKey());
            return persistedOrders.computeIfAbsent(command.idempotencyKey(), ignored ->
                    new CheckoutExecutionResult.SellerOrderReference(
                            command.sellerOrderId(), command.sellerPartyId(), "same-persisted-order"));
        };
        MarketplaceCheckoutExecutionCoordinator coordinator = coordinator(pricing(),
                request -> new CheckoutInventoryReservationPort.Reservation(
                        "reservation-1", "RESERVED", NOW.plusSeconds(300)), orders, progress);

        assertThrows(IllegalStateException.class,
                () -> coordinator.execute("tenant-a", "buyer-a", plan, ATTEMPT, LEASE));
        assertEquals(1, persistedOrders.size(), "downstream order succeeded before checkpoint write failed");
        assertEquals(CheckoutSellerProgressStatus.RESERVED,
                progress.findByAttempt("tenant-a", ATTEMPT).getFirst().status());

        CheckoutExecutionResult recovered =
                coordinator.execute("tenant-a", "buyer-a", plan, ATTEMPT, LEASE);

        assertEquals(1, recovered.sellerOrders().size());
        assertEquals(1, persistedOrders.size(), "idempotent replay must not create a second order");
        assertEquals(List.of(orderKeys.getFirst(), orderKeys.getFirst()), orderKeys);
        assertEquals("same-persisted-order",
                recovered.sellerOrders().getFirst().externalOrderReference());
        assertEquals(CheckoutSellerProgressStatus.ORDER_CREATED,
                progress.findByAttempt("tenant-a", ATTEMPT).getFirst().status());
    }

    @Test
    void quoteResolutionUsesAttemptScopedKeyAndRetriesRetrieveSameImmutableQuote() {
        UUID listing = UUID.randomUUID();
        CheckoutPlan plan = plan(listing);
        InMemoryProgress progress = new InMemoryProgress();
        List<String> quoteKeys = new ArrayList<>();
        int[] resolveCalls = {0};
        int[] retrieveCalls = {0};
        UUID planListing = listing;
        CheckoutPricingPort pricing = new CheckoutPricingPort() {
            @Override public CheckoutPriceQuote resolveQuote(String tenant, String buyer, UUID cart,
                    List<CheckoutPriceLineRequest> lines) {
                throw new AssertionError("durable execution must not call legacy quote resolution");
            }
            @Override public CheckoutPriceQuote resolveOrGetQuote(String tenant, String buyer, UUID cart,
                    UUID attempt, String key, List<CheckoutPriceLineRequest> lines) {
                quoteKeys.add(key);
                resolveCalls[0]++;
                return quote(lines.getFirst().listingId());
            }
            @Override public Optional<CheckoutPriceQuote> findQuote(String tenant, String buyer, String quoteId) {
                retrieveCalls[0]++;
                assertEquals("durable-quote", quoteId);
                return Optional.of(quote(planListing));
            }
        };
        CheckoutInventoryReservationPort inventory = request ->
                new CheckoutInventoryReservationPort.Reservation("reservation-1", "RESERVED", NOW.plusSeconds(300));
        CheckoutSellerOrderPort orders = command ->
                new CheckoutExecutionResult.SellerOrderReference(
                        command.sellerOrderId(), command.sellerPartyId(), "external-order");
        MarketplaceCheckoutExecutionCoordinator coordinator = coordinator(pricing, inventory, orders, progress);

        coordinator.execute("tenant-a", "buyer-a", plan, ATTEMPT, LEASE);
        coordinator.execute("tenant-a", "buyer-a", plan, ATTEMPT, LEASE);

        assertEquals(1, resolveCalls[0]);
        assertEquals(1, retrieveCalls[0]);
        assertEquals(1, quoteKeys.size());
        assertTrue(quoteKeys.getFirst().startsWith("marketplace-checkout-v1-"));
        assertTrue(quoteKeys.getFirst().length() < 200);
    }

    @Test
    void durableCheckoutCarriesExactConfigurationReferenceIntoSellerOrderSnapshot() {
        UUID listing = UUID.randomUUID();
        UUID cartId = UUID.randomUUID();
        UUID sellerOrderId = UUID.randomUUID();
        MarketplaceCartLine cartLine = new MarketplaceCartLine(
                listing, "offering-a", "seller-a", "price-quote-a", 1, "configuration-immutable-42");
        CheckoutPlan plan = new CheckoutPlan(cartId, "tenant-a", "buyer-a",
                List.of(new SellerOrderDraft(sellerOrderId, "seller-a", List.of(cartLine))));
        InMemoryProgress progress = new InMemoryProgress();
        CheckoutPricingPort pricing = new CheckoutPricingPort() {
            private CheckoutPriceQuote stored;
            @Override public CheckoutPriceQuote resolveQuote(String tenant, String buyer, UUID cart,
                    List<CheckoutPriceLineRequest> lines) {
                throw new AssertionError("durable path must use attempt-aware quote resolution");
            }
            @Override public CheckoutPriceQuote resolveOrGetQuote(String tenant, String buyer, UUID cart,
                    UUID attempt, String key, List<CheckoutPriceLineRequest> lines) {
                assertEquals("configuration-immutable-42", lines.getFirst().configurationRef());
                stored = new CheckoutPriceQuote("durable-quote-config", "IDR", NOW.plusSeconds(120),
                        List.of(new PricedCheckoutLine(listing, "offering-a", "seller-a", "price-quote-a",
                                "product-a", "Configured item", BigDecimal.ONE, "EA",
                                new BigDecimal("15000"), "IDR", "configuration-immutable-42")));
                return stored;
            }
            @Override public Optional<CheckoutPriceQuote> findQuote(String tenant, String buyer, String quoteId) {
                return Optional.ofNullable(stored);
            }
        };
        CheckoutInventoryReservationPort inventory = request ->
                new CheckoutInventoryReservationPort.Reservation("reservation-config", "RESERVED", NOW.plusSeconds(300));
        List<MarketplaceOrderLine> persistedLines = new ArrayList<>();
        CheckoutSellerOrderPort orders = command -> {
            persistedLines.addAll(command.lines());
            return new CheckoutExecutionResult.SellerOrderReference(
                    command.sellerOrderId(), command.sellerPartyId(), "configured-order");
        };
        MarketplaceCheckoutExecutionCoordinator coordinator = coordinator(pricing, inventory, orders, progress);

        coordinator.execute("tenant-a", "buyer-a", plan, ATTEMPT, LEASE);

        assertEquals(1, persistedLines.size());
        assertEquals("configuration-immutable-42", persistedLines.getFirst().configurationRef());
    }

    @Test
    void rejectsPricingQuoteThatDoesNotMatchSelectedConfigurationReference() {
        UUID listing = UUID.randomUUID();
        UUID cartId = UUID.randomUUID();
        MarketplaceCartLine line = new MarketplaceCartLine(
                listing, "offering-a", "seller-a", "price-quote-a", 1, "configuration-expected");
        CheckoutPlan plan = new CheckoutPlan(cartId, "tenant-a", "buyer-a",
                List.of(new SellerOrderDraft(UUID.randomUUID(), "seller-a", List.of(line))));
        CheckoutPricingPort pricing = new CheckoutPricingPort() {
            @Override public CheckoutPriceQuote resolveQuote(String tenant, String buyer, UUID cart,
                    List<CheckoutPriceLineRequest> lines) {
                throw new AssertionError("durable path must use attempt-aware quote resolution");
            }
            @Override public CheckoutPriceQuote resolveOrGetQuote(String tenant, String buyer, UUID cart,
                    UUID attempt, String key, List<CheckoutPriceLineRequest> lines) {
                return new CheckoutPriceQuote("quote-config-mismatch", "IDR", NOW.plusSeconds(120),
                        List.of(new PricedCheckoutLine(listing, "offering-a", "seller-a", "price-quote-a",
                                "product-a", "Configured item", BigDecimal.ONE, "EA",
                                new BigDecimal("15000"), "IDR", "configuration-other")));
            }
        };
        CheckoutInventoryReservationPort inventory = request -> {
            fail("Inventory must not be called when Pricing changed the selected configuration");
            return null;
        };
        CheckoutSellerOrderPort orders = command -> {
            fail("Order must not be created for a mismatched configuration");
            return null;
        };
        MarketplaceCheckoutExecutionCoordinator coordinator = coordinator(pricing, inventory, orders,
                new InMemoryProgress());

        assertThrows(IllegalStateException.class,
                () -> coordinator.execute("tenant-a", "buyer-a", plan, ATTEMPT, LEASE));
    }

    @Test
    void staleLeaseCannotPersistAReservationCheckpoint() {
        UUID listing = UUID.randomUUID();
        CheckoutPlan plan = plan(listing);
        InMemoryProgress progress = new InMemoryProgress();
        progress.rejectWrites = true;
        int[] inventoryCalls = {0};
        CheckoutInventoryReservationPort inventory = request -> {
            inventoryCalls[0]++;
            return new CheckoutInventoryReservationPort.Reservation(
                    "reservation-1", "RESERVED", NOW.plusSeconds(300));
        };
        CheckoutSellerOrderPort orders = command -> {
            fail("seller order must not be created after lease-fenced checkpoint write fails");
            return null;
        };
        MarketplaceCheckoutExecutionCoordinator coordinator = coordinator(pricing(), inventory, orders, progress);

        assertThrows(IllegalStateException.class,
                () -> coordinator.execute("tenant-a", "buyer-a", plan, ATTEMPT, LEASE));
        assertEquals(1, inventoryCalls[0]);
        assertEquals(CheckoutSellerProgressStatus.QUOTED,
                progress.findByAttempt("tenant-a", ATTEMPT).getFirst().status());
    }

    private static MarketplaceCheckoutExecutionCoordinator coordinator(CheckoutPricingPort pricing,
            CheckoutInventoryReservationPort inventory, CheckoutSellerOrderPort orders,
            InMemoryProgress progress) {
        return new MarketplaceCheckoutExecutionCoordinator(pricing, inventory, orders,
                Clock.fixed(NOW, ZoneOffset.UTC), progress);
    }

    private static CheckoutPricingPort pricing() {
        Map<String, CheckoutPricingPort.CheckoutPriceQuote> snapshots = new HashMap<>();
        return new CheckoutPricingPort() {
            private CheckoutPricingPort.CheckoutPriceQuote resolve(List<CheckoutPriceLineRequest> lines) {
                CheckoutPricingPort.CheckoutPriceQuote result = quote(lines.getFirst().listingId());
                snapshots.put(result.quoteId(), result);
                return result;
            }
            @Override public CheckoutPriceQuote resolveQuote(String tenant, String buyer, UUID cart,
                    List<CheckoutPriceLineRequest> lines) {
                return resolve(lines);
            }
            @Override public CheckoutPriceQuote resolveOrGetQuote(String tenant, String buyer, UUID cart,
                    UUID attempt, String key, List<CheckoutPriceLineRequest> lines) {
                return resolve(lines);
            }
            @Override public Optional<CheckoutPriceQuote> findQuote(String tenant, String buyer, String quoteId) {
                return Optional.ofNullable(snapshots.get(quoteId));
            }
        };
    }

    private static CheckoutPricingPort.CheckoutPriceQuote quote(UUID listing) {
        return new CheckoutPricingPort.CheckoutPriceQuote("durable-quote", "IDR",
                NOW.plusSeconds(120), List.of(new CheckoutPricingPort.PricedCheckoutLine(
                listing, "offering-a", "seller-a", "price-quote-a", "product-a", "Item A",
                BigDecimal.ONE, "EA", new BigDecimal("1000"), "IDR")));
    }

    private static CheckoutPlan plan(UUID listing) {
        MarketplaceCartLine line = new MarketplaceCartLine(listing, "offering-a", "seller-a", "price-quote-a", 1);
        return new CheckoutPlan(UUID.fromString("00000000-0000-0000-0000-000000000303"),
                "tenant-a", "buyer-a", List.of(new SellerOrderDraft(
                UUID.fromString("00000000-0000-0000-0000-000000000404"), "seller-a", List.of(line))));
    }

    private static final class InMemoryProgress implements CheckoutSellerProgressRepository {
        private final Map<UUID, CheckoutSellerProgress> records = new HashMap<>();
        boolean rejectWrites;
        boolean rejectOrderCreatedOnce;

        @Override public CheckoutSellerProgress createOrLoad(CheckoutSellerProgress proposed) {
            return records.computeIfAbsent(proposed.sellerOrderId(), ignored -> proposed);
        }
        @Override public Optional<CheckoutSellerProgress> find(String tenant, UUID attempt, UUID order) {
            return Optional.ofNullable(records.get(order))
                    .filter(p -> p.tenantId().equals(tenant) && p.checkoutAttemptId().equals(attempt));
        }
        @Override public List<CheckoutSellerProgress> findByAttempt(String tenant, UUID attempt) {
            return records.values().stream().filter(p -> p.tenantId().equals(tenant)
                    && p.checkoutAttemptId().equals(attempt)).toList();
        }
        @Override public CheckoutSellerProgress saveUnderLease(CheckoutSellerProgress progress,
                long expectedVersion, UUID leaseToken, Instant now) {
            if (rejectWrites || !LEASE.equals(leaseToken))
                throw new IllegalStateException("lease lost");
            if (rejectOrderCreatedOnce && progress.status() == CheckoutSellerProgressStatus.ORDER_CREATED) {
                rejectOrderCreatedOnce = false;
                throw new IllegalStateException("simulate crash after downstream order success");
            }
            CheckoutSellerProgress current = records.get(progress.sellerOrderId());
            if (current == null || current.version() != expectedVersion)
                throw new IllegalStateException("stale progress version");
            records.put(progress.sellerOrderId(), progress);
            return progress;
        }
    }
}
