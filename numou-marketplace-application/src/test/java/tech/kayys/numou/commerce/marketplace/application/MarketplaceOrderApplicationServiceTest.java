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

class MarketplaceOrderApplicationServiceTest {
    private static final Instant NOW = Instant.parse("2026-10-28T00:00:00Z");

    @Test void createUsesTrustedTenantAndActorAndSupportsLifecycle() {
        InMemoryOrders orders = new InMemoryOrders();
        MarketplaceOrderApplicationService service = service(orders, new AllowAll(), "tenant-a", "buyer-a");
        MarketplaceOrder created = service.create("request-1", List.of(line()), "IDR");
        assertEquals("tenant-a", created.tenantId());
        assertEquals("buyer-a", created.buyerId());
        assertEquals(MarketplaceOrderStatus.CREATED, created.status());
        assertEquals(MarketplaceOrderStatus.SUBMITTED, service.submit(created.id()).status());
        assertTrue(orders.findByTenantAndId("tenant-a", created.id()).isPresent());
    }

    @Test void identicalRetryReturnsSameOrderAndChangedPayloadConflicts() {
        InMemoryOrders orders = new InMemoryOrders();
        MarketplaceOrderApplicationService service = service(orders, new AllowAll(), "tenant-a", "buyer-a");
        MarketplaceOrder first = service.create("same-key", List.of(line()), "IDR");
        MarketplaceOrder retry = service.create("same-key", List.of(line()), "IDR");
        assertEquals(first.id(), retry.id());
        MarketplaceOrderLine changed = new MarketplaceOrderLine("line-1", "other-product", "offer-1",
                "seller-1", "Fresh produce", new BigDecimal("2"), "kg", new BigDecimal("12500"), "IDR");
        assertThrows(MarketplaceOrderIdempotencyConflictException.class,
                () -> service.create("same-key", List.of(changed), "IDR"));
    }

    @Test void tenantContextCannotBeOverriddenByRequestAndMissingContextFailsClosed() {
        InMemoryOrders orders = new InMemoryOrders();
        MarketplaceOrderApplicationService service = service(orders, new AllowAll(), "tenant-a", "buyer-a");
        MarketplaceOrder order = service.create("tenant-key", List.of(line()), "IDR");
        assertTrue(orders.findByTenantAndId("tenant-b", order.id()).isEmpty());
        MarketplaceOrderApplicationService missing = service(orders, new AllowAll(), "", "buyer-a");
        assertThrows(SecurityException.class, () -> missing.create("missing-context", List.of(line()), "IDR"));
    }

    @Test void tenantMismatchDoesNotRevealOrder() {
        InMemoryOrders orders = new InMemoryOrders();
        MarketplaceOrderApplicationService service = service(orders, new AllowAll(), "tenant-a", "buyer-a");
        MarketplaceOrder order = service.create("request-1", List.of(line()), "IDR");
        MarketplaceOrderApplicationService otherTenant = service(orders, new AllowAll(), "tenant-b", "buyer-a");
        assertThrows(IllegalArgumentException.class, () -> otherTenant.submit(order.id()));
        assertEquals(MarketplaceOrderStatus.CREATED,
                orders.findByTenantAndId("tenant-a", order.id()).orElseThrow().status());
    }

    @Test void concurrentStatusChangeIsReportedRatherThanOverwritten() {
        InMemoryOrders orders = new InMemoryOrders();
        MarketplaceOrderApplicationService service = service(orders, new AllowAll(), "tenant-a", "buyer-a");
        MarketplaceOrder order = service.create("request-1", List.of(line()), "IDR");
        orders.concurrentTransitionOnNextReplace = true;
        assertThrows(MarketplaceOrderConcurrentModificationException.class, () -> service.submit(order.id()));
    }

    @Test void authorizationIsCheckedBeforeIdempotencyClaim() {
        InMemoryOrders orders = new InMemoryOrders();
        MarketplaceOrderAuthorization deny = new AllowAll() {
            @Override public void requireBuyer(String t, String a, MarketplaceOrder o) {
                throw new SecurityException("denied");
            }
        };
        MarketplaceOrderApplicationService service = service(orders, deny, "tenant-a", "attacker");
        assertThrows(SecurityException.class, () -> service.create("denied-key", List.of(line()), "IDR"));
        assertTrue(orders.data.isEmpty());
        assertTrue(orders.idempotency.isEmpty());
    }

    @Test void mixedSellerCartMustBeSplitBeforeCreatingOrders() {
        InMemoryOrders orders = new InMemoryOrders();
        MarketplaceOrderApplicationService service = service(orders, new AllowAll(), "tenant-a", "buyer-a");
        MarketplaceOrderLine other = new MarketplaceOrderLine("line-2", "produce-2", "offer-2", "seller-2",
                "Eggs", BigDecimal.ONE, "dozen", new BigDecimal("30000"), "IDR");
        assertThrows(IllegalArgumentException.class,
                () -> service.create("mixed", List.of(line(), other), "IDR"));
        assertTrue(orders.data.isEmpty());
    }

    @Test void checkoutAdapterUsesPlannedOrderIdAndPersistsPreparationReferences() {
        InMemoryOrders orders = new InMemoryOrders();
        MarketplaceOrderApplicationService service = service(orders, new AllowAll(), "tenant-a", "buyer-a");
        MarketplaceCheckoutSellerOrderAdapter adapter = new MarketplaceCheckoutSellerOrderAdapter(service);
        UUID plannedId = UUID.fromString("00000000-0000-0000-0000-000000000123");
        CheckoutSellerOrderPort.SellerOrderCommand command = new CheckoutSellerOrderPort.SellerOrderCommand(
                "tenant-a", "buyer-a", UUID.fromString("00000000-0000-0000-0000-000000000456"),
                plannedId, "seller-1", "tenant-a:cart:seller-order", "reservation-123", "quote-123",
                "IDR", List.of(line()));

        CheckoutExecutionResult.SellerOrderReference first = adapter.createOrGet(command);
        CheckoutExecutionResult.SellerOrderReference retry = adapter.createOrGet(command);
        MarketplaceOrder persisted = orders.findByTenantAndId("tenant-a", plannedId).orElseThrow();

        assertEquals(plannedId, first.orderId());
        assertEquals(first, retry);
        assertEquals("reservation-123", persisted.inventoryReservationId());
        assertEquals("quote-123", persisted.pricingQuoteId());
    }

    @Test void checkoutAdapterRejectsCommandOutsideTrustedContext() {
        InMemoryOrders orders = new InMemoryOrders();
        MarketplaceCheckoutSellerOrderAdapter adapter = new MarketplaceCheckoutSellerOrderAdapter(
                service(orders, new AllowAll(), "tenant-a", "buyer-a"));
        CheckoutSellerOrderPort.SellerOrderCommand command = new CheckoutSellerOrderPort.SellerOrderCommand(
                "tenant-b", "buyer-a", UUID.randomUUID(), UUID.randomUUID(), "seller-1", "key",
                "reservation-1", "quote-1", "IDR", List.of(line()));
        assertThrows(SecurityException.class, () -> adapter.createOrGet(command));
        assertTrue(orders.data.isEmpty());
    }

    private static MarketplaceOrderApplicationService service(InMemoryOrders orders,
            MarketplaceOrderAuthorization auth, String tenant, String actor) {
        return new MarketplaceOrderApplicationService(orders, auth, () -> tenant, () -> actor,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static MarketplaceOrderLine line() {
        return new MarketplaceOrderLine("line-1", "produce-1", "offer-1", "seller-1",
                "Fresh produce", new BigDecimal("2"), "kg", new BigDecimal("12500"), "IDR");
    }

    private static class AllowAll implements MarketplaceOrderAuthorization {
        public void requireBuyer(String t, String a, MarketplaceOrder o) {
            if (!t.equals(o.tenantId()) || !a.equals(o.buyerId())) throw new SecurityException("buyer unauthorized");
        }
        public void requireSeller(String t, String a, String s, MarketplaceOrder o) {
            if (!t.equals(o.tenantId()) || !a.equals("seller-actor")
                    || o.lines().stream().anyMatch(l -> !s.equals(l.sellerId())))
                throw new SecurityException("seller unauthorized");
        }
        public void requireFulfillmentOperator(String t, String a, MarketplaceOrder o) {
            if (!t.equals(o.tenantId()) || a == null || a.isBlank()) throw new SecurityException("operator unauthorized");
        }
    }

    private static final class InMemoryOrders implements MarketplaceOrderRepository {
        private final Map<UUID, MarketplaceOrder> data = new HashMap<>();
        private final Map<String, Claim> idempotency = new HashMap<>();
        private boolean concurrentTransitionOnNextReplace;

        public void create(MarketplaceOrder o) {
            if (data.putIfAbsent(o.id(), o) != null) throw new IllegalStateException("duplicate order");
        }
        public MarketplaceOrder createOrGet(String tenant, String key, String fingerprint, MarketplaceOrder proposed) {
            String scopedKey = tenant + ":" + key;
            Claim existing = idempotency.get(scopedKey);
            if (existing != null) {
                if (!existing.fingerprint.equals(fingerprint))
                    throw new MarketplaceOrderIdempotencyConflictException("key reused with changed request");
                return existing.order;
            }
            create(proposed);
            idempotency.put(scopedKey, new Claim(fingerprint, proposed));
            return proposed;
        }
        public Optional<MarketplaceOrder> findByTenantAndId(String t, UUID id) {
            MarketplaceOrder o = data.get(id);
            return o != null && o.tenantId().equals(t) ? Optional.of(o) : Optional.empty();
        }
        public boolean replaceIfCurrentStatus(String t, UUID id, MarketplaceOrderStatus expected,
                                               MarketplaceOrder replacement) {
            MarketplaceOrder current = data.get(id);
            if (concurrentTransitionOnNextReplace && current != null) {
                concurrentTransitionOnNextReplace = false;
                data.put(id, current.submit(NOW));
                current = data.get(id);
            }
            if (current == null || !current.tenantId().equals(t) || current.status() != expected
                    || !replacement.id().equals(id) || !replacement.tenantId().equals(t)) return false;
            data.put(id, replacement);
            return true;
        }
        private record Claim(String fingerprint, MarketplaceOrder order) { }
    }
}
