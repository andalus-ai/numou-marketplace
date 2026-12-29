package tech.kayys.numou.commerce.marketplace.application;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.commerce.marketplace.application.port.*;
import tech.kayys.numou.commerce.marketplace.domain.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class MarketplaceCartCheckoutAttemptServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-29T13:00:00Z");

    @Test
    void successfulAttemptCompletesCartOnlyAfterFullSellerResult() {
        Fixture f = new Fixture();

        CheckoutExecutionResult result = f.checkout.checkout(f.cart.id(), "checkout-key");

        assertEquals(2, result.sellerOrders().size());
        assertEquals(MarketplaceCartStatus.CHECKED_OUT, f.carts.getCart(f.cart.id()).status());
        assertEquals("checkout-key", f.carts.getCart(f.cart.id()).checkoutIdempotencyKey());
        assertEquals(1, f.attempts.executions);
    }

    @Test
    void failedAttemptLeavesBoundPendingCartAndRetryUsesSamePlanAndKey() {
        Fixture f = new Fixture();
        f.attempts.failNext = true;

        assertThrows(IllegalStateException.class, () -> f.checkout.checkout(f.cart.id(), "checkout-key"));
        MarketplaceCart pending = f.carts.getCart(f.cart.id());
        assertEquals(MarketplaceCartStatus.CHECKOUT_PENDING, pending.status());
        assertEquals("checkout-key", pending.checkoutIdempotencyKey());

        CheckoutExecutionResult recovered = f.checkout.checkout(f.cart.id(), "checkout-key");

        assertEquals(2, recovered.sellerOrders().size());
        assertEquals(MarketplaceCartStatus.CHECKED_OUT, f.carts.getCart(f.cart.id()).status());
        assertEquals(2, f.attempts.plans.size());
        assertEquals(f.attempts.plans.getFirst().sellerOrders(), f.attempts.plans.getLast().sellerOrders());
        assertEquals(List.of("checkout-key", "checkout-key"), f.attempts.keys);
        assertEquals(1, f.attempts.executions);
    }

    @Test
    void completedCheckoutCanReplayOnlyWithItsOriginalKey() {
        Fixture f = new Fixture();
        CheckoutExecutionResult first = f.checkout.checkout(f.cart.id(), "checkout-key");

        CheckoutExecutionResult replay = f.checkout.checkout(f.cart.id(), "checkout-key");

        assertEquals(first, replay);
        assertEquals(1, f.attempts.executions);
        assertEquals(2, f.attempts.plans.size());
        assertEquals(first.sellerOrders().stream().map(CheckoutExecutionResult.SellerOrderReference::orderId).toList(),
                f.attempts.plans.getLast().sellerOrders().stream().map(SellerOrderDraft::orderId).toList());
        assertThrows(IllegalArgumentException.class,
                () -> f.checkout.checkout(f.cart.id(), "different-key"));
    }

    @Test
    void incompleteSellerResultNeverMarksCartCheckedOut() {
        Fixture f = new Fixture();
        f.attempts.returnIncomplete = true;

        assertThrows(IllegalStateException.class,
                () -> f.checkout.checkout(f.cart.id(), "checkout-key"));
        assertEquals(MarketplaceCartStatus.CHECKOUT_PENDING, f.carts.getCart(f.cart.id()).status());

        f.attempts.returnIncomplete = false;
        f.checkout.checkout(f.cart.id(), "checkout-key");
        assertEquals(MarketplaceCartStatus.CHECKED_OUT, f.carts.getCart(f.cart.id()).status());
    }

    @Test
    void differentKeyCannotTakeOverPendingCheckout() {
        Fixture f = new Fixture();
        f.attempts.failNext = true;
        assertThrows(IllegalStateException.class, () -> f.checkout.checkout(f.cart.id(), "checkout-key"));
        assertThrows(IllegalArgumentException.class,
                () -> f.checkout.checkout(f.cart.id(), "different-key"));
        assertEquals(1, f.attempts.plans.size());
    }

    private static final class Fixture {
        final InMemoryCarts repository = new InMemoryCarts();
        final MarketplaceCartApplicationService carts = new MarketplaceCartApplicationService(
                repository, () -> "tenant-a", () -> "buyer-a", Clock.fixed(NOW, ZoneOffset.UTC));
        final MarketplaceCart cart = createCart();
        final RecordingAttempts attempts = new RecordingAttempts();
        final MarketplaceCartCheckoutAttemptService checkout =
                new MarketplaceCartCheckoutAttemptService(carts, attempts);

        private MarketplaceCart createCart() {
            MarketplaceCart created = carts.createCart();
            carts.addLine(created.id(), new MarketplaceCartLine(
                    UUID.randomUUID(), "offering-a", "seller-a", "quote-a", 1));
            carts.addLine(created.id(), new MarketplaceCartLine(
                    UUID.randomUUID(), "offering-b", "seller-b", "quote-b", 1));
            return carts.getCart(created.id());
        }
    }

    private static final class RecordingAttempts implements MarketplaceCheckoutAttemptPort {
        final Map<String, CheckoutExecutionResult> completed = new HashMap<>();
        final List<CheckoutPlan> plans = new ArrayList<>();
        final List<String> keys = new ArrayList<>();
        boolean failNext;
        boolean returnIncomplete;
        int executions;

        @Override public CheckoutExecutionResult checkout(CheckoutPlan plan, String idempotencyKey) {
            plans.add(plan);
            keys.add(idempotencyKey);
            CheckoutExecutionResult replay = completed.get(idempotencyKey);
            if (replay != null) return replay;
            if (failNext) {
                failNext = false;
                throw new IllegalStateException("simulated attempt failure");
            }
            executions++;
            List<CheckoutExecutionResult.SellerOrderReference> refs = plan.sellerOrders().stream()
                    .map(order -> new CheckoutExecutionResult.SellerOrderReference(
                            order.orderId(), order.sellerPartyId(), "order-" + order.sellerPartyId()))
                    .toList();
            if (returnIncomplete) return new CheckoutExecutionResult(List.of(refs.getFirst()));
            CheckoutExecutionResult result = new CheckoutExecutionResult(refs);
            completed.put(idempotencyKey, result);
            return result;
        }
    }

    private static final class InMemoryCarts implements MarketplaceCartRepository {
        final Map<UUID, MarketplaceCart> records = new HashMap<>();
        @Override public Optional<MarketplaceCart> findByTenantBuyerAndId(String tenant, String buyer, UUID id) {
            return Optional.ofNullable(records.get(id))
                    .filter(cart -> cart.tenantId().equals(tenant) && cart.buyerPartyId().equals(buyer));
        }
        @Override public MarketplaceCart save(MarketplaceCart cart, Instant expectedUpdatedAt) {
            MarketplaceCart current = records.get(cart.id());
            if (expectedUpdatedAt == null) {
                if (current != null) throw new IllegalStateException("cart already exists");
            } else if (current == null || !current.updatedAt().equals(expectedUpdatedAt)) {
                throw new IllegalStateException("stale cart");
            }
            records.put(cart.id(), cart);
            return cart;
        }
    }
}
