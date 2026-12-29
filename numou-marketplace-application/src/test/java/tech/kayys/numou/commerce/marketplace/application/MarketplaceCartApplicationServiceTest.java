package tech.kayys.numou.commerce.marketplace.application;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceCartRepository;
import tech.kayys.numou.commerce.marketplace.domain.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class MarketplaceCartApplicationServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-29T12:00:00Z");

    @Test
    void beginCheckoutPersistsPendingCartBeforeReturningDeterministicSellerOrders() {
        InMemoryCarts repository = new InMemoryCarts();
        MarketplaceCartApplicationService service = service(repository, "tenant-a", "buyer-a");
        MarketplaceCart created = service.createCart();
        service.addLine(created.id(), new MarketplaceCartLine(
                UUID.randomUUID(), "offering-a", "seller-a", "quote-a", 1, "configuration-42"));
        service.addLine(created.id(), new MarketplaceCartLine(
                UUID.randomUUID(), "offering-b", "seller-b", "quote-b", 2));

        CheckoutPlan plan = service.beginCheckout(created.id());
        MarketplaceCart persisted = repository.findByTenantBuyerAndId(
                "tenant-a", "buyer-a", created.id()).orElseThrow();

        assertEquals(MarketplaceCartStatus.CHECKOUT_PENDING, persisted.status());
        assertEquals(2, persisted.lines().size());
        assertEquals("configuration-42", persisted.lines().getFirst().configurationRef());
        assertEquals(2, plan.sellerOrders().size());

        CheckoutPlan replayPlan = service.resumeCheckout(created.id());
        assertEquals(plan.sellerOrders().stream().map(SellerOrderDraft::orderId).toList(),
                replayPlan.sellerOrders().stream().map(SellerOrderDraft::orderId).toList());
    }

    @Test
    void configurationSnapshotReferenceCanChangeOnlyWithRefreshedQuoteAndSurvivesCheckoutReplay() {
        InMemoryCarts repository = new InMemoryCarts();
        MarketplaceCartApplicationService service = service(repository, "tenant-a", "buyer-a");
        MarketplaceCart cart = service.createCart();
        UUID listing = UUID.randomUUID();

        MarketplaceCartLine initial = new MarketplaceCartLine(
                listing, "offering-configurable", "seller-a", "quote-v1", 1, "configuration-snapshot-v1");
        service.addLine(cart.id(), initial);
        service.changeQuantity(cart.id(), listing, 3);

        MarketplaceCartLine quantityChanged = service.getCart(cart.id()).lines().getFirst();
        assertEquals("configuration-snapshot-v1", quantityChanged.configurationRef());

        MarketplaceCartLine changedConfigurationWithoutNewQuote = new MarketplaceCartLine(
                listing, "offering-configurable", "seller-a", "quote-v1", 3, "configuration-snapshot-v2");
        assertThrows(IllegalArgumentException.class,
                () -> service.replaceLine(cart.id(), changedConfigurationWithoutNewQuote));

        MarketplaceCartLine refreshed = new MarketplaceCartLine(
                listing, "offering-configurable", "seller-a", "quote-v2", 3, "configuration-snapshot-v2");
        service.replaceLine(cart.id(), refreshed);
        CheckoutPlan plan = service.beginCheckout(cart.id(), "config-attempt-1");

        MarketplaceCart persisted = service.getCart(cart.id());
        assertEquals("configuration-snapshot-v2", persisted.lines().getFirst().configurationRef());
        assertEquals("quote-v2", persisted.lines().getFirst().priceQuoteId());
        assertEquals("configuration-snapshot-v2",
                plan.sellerOrders().getFirst().lines().getFirst().configurationRef());

        CheckoutPlan replay = service.resumeCheckout(cart.id(), "config-attempt-1");
        assertEquals("configuration-snapshot-v2",
                replay.sellerOrders().getFirst().lines().getFirst().configurationRef());
    }

    @Test
    void cartBindsPendingAndCompletedCheckoutToOneIdempotencyKey() {
        InMemoryCarts repository = new InMemoryCarts();
        MarketplaceCartApplicationService service = service(repository, "tenant-a", "buyer-a");
        MarketplaceCart cart = service.createCart();
        service.addLine(cart.id(), new MarketplaceCartLine(
                UUID.randomUUID(), "offering-a", "seller-a", "quote-a", 1));

        CheckoutPlan first = service.beginCheckout(cart.id(), "attempt-key-1");
        assertEquals("attempt-key-1", service.getCart(cart.id()).checkoutIdempotencyKey());
        CheckoutPlan resumed = service.resumeCheckout(cart.id(), "attempt-key-1");
        assertEquals(first.sellerOrders(), resumed.sellerOrders());
        assertThrows(IllegalArgumentException.class,
                () -> service.resumeCheckout(cart.id(), "different-key"));

        service.completeCheckout(cart.id());
        CheckoutPlan replay = service.replayCheckoutPlan(cart.id(), "attempt-key-1");
        assertEquals(first.sellerOrders(), replay.sellerOrders());
        assertThrows(IllegalArgumentException.class,
                () -> service.replayCheckoutPlan(cart.id(), "different-key"));
    }

    @Test
    void cartMutationsUseTrustedTenantBuyerAndOptimisticVersion() {
        InMemoryCarts repository = new InMemoryCarts();
        MarketplaceCartApplicationService owner = service(repository, "tenant-a", "buyer-a");
        MarketplaceCart cart = owner.createCart();
        UUID listing = UUID.randomUUID();
        owner.addLine(cart.id(), new MarketplaceCartLine(listing, "offering-a", "seller-a", "quote-a", 1));

        MarketplaceCartApplicationService otherBuyer = service(repository, "tenant-a", "buyer-b");
        assertThrows(IllegalArgumentException.class, () -> otherBuyer.getCart(cart.id()));

        MarketplaceCart current = owner.getCart(cart.id());
        MarketplaceCart stale = current.changeQuantity(listing, 3, NOW.plusSeconds(10));
        owner.changeQuantity(cart.id(), listing, 2);
        assertThrows(IllegalStateException.class, () -> repository.save(stale, current.updatedAt()));
        assertEquals(2, owner.getCart(cart.id()).lines().getFirst().quantity());
    }

    @Test
    void checkoutCompletionOccursOnlyAfterPendingStateAndCannotBeRepeated() {
        InMemoryCarts repository = new InMemoryCarts();
        MarketplaceCartApplicationService service = service(repository, "tenant-a", "buyer-a");
        MarketplaceCart cart = service.createCart();
        service.addLine(cart.id(), new MarketplaceCartLine(
                UUID.randomUUID(), "offering-a", "seller-a", "quote-a", 1));

        service.beginCheckout(cart.id());
        MarketplaceCart completed = service.completeCheckout(cart.id());

        assertEquals(MarketplaceCartStatus.CHECKED_OUT, completed.status());
        assertEquals(completed, service.completeCheckout(cart.id()));
        assertThrows(IllegalStateException.class, () -> service.resumeCheckout(cart.id()));
    }

    @Test
    void missingTrustedContextFailsClosed() {
        MarketplaceCartApplicationService service = service(new InMemoryCarts(), "", "buyer-a");
        assertThrows(SecurityException.class, service::createCart);
    }

    private static MarketplaceCartApplicationService service(InMemoryCarts carts, String tenant, String buyer) {
        return new MarketplaceCartApplicationService(carts, () -> tenant, () -> buyer,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static final class InMemoryCarts implements MarketplaceCartRepository {
        private final Map<UUID, MarketplaceCart> records = new HashMap<>();

        @Override public Optional<MarketplaceCart> findByTenantBuyerAndId(String tenant, String buyer, UUID id) {
            return Optional.ofNullable(records.get(id))
                    .filter(cart -> cart.tenantId().equals(tenant) && cart.buyerPartyId().equals(buyer));
        }

        @Override public MarketplaceCart save(MarketplaceCart cart, Instant expectedUpdatedAt) {
            MarketplaceCart current = records.get(cart.id());
            if (expectedUpdatedAt == null) {
                if (current != null) throw new IllegalStateException("cart already exists");
            } else if (current == null || !current.updatedAt().equals(expectedUpdatedAt)
                    || !current.tenantId().equals(cart.tenantId())
                    || !current.buyerPartyId().equals(cart.buyerPartyId())) {
                throw new IllegalStateException("stale cart");
            }
            records.put(cart.id(), cart);
            return cart;
        }
    }
}
