package tech.kayys.numou.commerce.marketplace.application;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tech.kayys.numou.commerce.marketplace.application.port.*;
import tech.kayys.numou.commerce.marketplace.domain.*;

class MarketplaceCheckoutApplicationServiceTest {
    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    @Test void persistsPendingCartAndCompletesAfterAllSellerOrdersAreReturned() {
        Fixture f = new Fixture();
        CheckoutExecutionResult result = f.service.checkout(f.cart.id(), T0.plusSeconds(1));
        assertEquals(MarketplaceCartStatus.CHECKED_OUT, f.repository.saved.getLast().status());
        assertEquals(2, result.sellerOrders().size());
        assertEquals(2, f.execution.plans.getFirst().sellerOrders().size());
    }

    @Test void failedExecutionLeavesCartPendingAndRetryReusesStableOrderIds() {
        Fixture f = new Fixture();
        f.execution.failFirst = true;
        assertThrows(IllegalStateException.class, () -> f.service.checkout(f.cart.id(), T0.plusSeconds(1)));
        MarketplaceCart pending = f.repository.current;
        assertEquals(MarketplaceCartStatus.CHECKOUT_PENDING, pending.status());
        CheckoutPlan firstPlan = f.execution.plans.getFirst();

        f.service.checkout(f.cart.id(), T0.plusSeconds(2));
        CheckoutPlan retryPlan = f.execution.plans.getLast();
        assertEquals(firstPlan.sellerOrders(), retryPlan.sellerOrders());
        assertEquals(MarketplaceCartStatus.CHECKED_OUT, f.repository.current.status());
    }

    @Test void rejectsExecutionResultThatDoesNotMatchSellerPlan() {
        Fixture f = new Fixture();
        f.execution.returnIncomplete = true;
        assertThrows(IllegalStateException.class, () -> f.service.checkout(f.cart.id(), T0.plusSeconds(1)));
        assertEquals(MarketplaceCartStatus.CHECKOUT_PENDING, f.repository.current.status());
    }

    private static final class Fixture {
        final UUID cartId = UUID.randomUUID();
        final MarketplaceCart cart = new MarketplaceCart(cartId, "tenant-a", "buyer-a",
                List.of(line("seller-a"), line("seller-b")), MarketplaceCartStatus.ACTIVE, T0, T0);
        final InMemoryCartRepository repository = new InMemoryCartRepository(cart);
        final RecordingExecution execution = new RecordingExecution();
        final MarketplaceCheckoutApplicationService service = new MarketplaceCheckoutApplicationService(
                repository, () -> "tenant-a", () -> "buyer-a", execution);
    }

    private static MarketplaceCartLine line(String seller) {
        return new MarketplaceCartLine(UUID.randomUUID(), "offering-" + seller, seller, "quote-" + seller, 1);
    }

    private static final class InMemoryCartRepository implements MarketplaceCartRepository {
        MarketplaceCart current;
        final List<MarketplaceCart> saved = new ArrayList<>();
        InMemoryCartRepository(MarketplaceCart initial) { current = initial; }
        @Override public Optional<MarketplaceCart> findByTenantBuyerAndId(String tenant, String buyer, UUID id) {
            if (!"tenant-a".equals(tenant) || !"buyer-a".equals(buyer) || !current.id().equals(id)) return Optional.empty();
            return Optional.of(current);
        }
        @Override public MarketplaceCart save(MarketplaceCart cart, Instant expectedUpdatedAt) {
            if (expectedUpdatedAt == null || !current.updatedAt().equals(expectedUpdatedAt))
                throw new IllegalStateException("stale cart");
            current = cart;
            saved.add(cart);
            return cart;
        }
    }

    private static final class RecordingExecution implements CheckoutExecutionPort {
        final List<CheckoutPlan> plans = new ArrayList<>();
        boolean failFirst;
        boolean returnIncomplete;
        @Override public CheckoutExecutionResult execute(String tenant, String buyer, CheckoutPlan plan) {
            plans.add(plan);
            if (failFirst) { failFirst = false; throw new IllegalStateException("simulated downstream failure"); }
            List<CheckoutExecutionResult.SellerOrderReference> refs = plan.sellerOrders().stream()
                    .map(order -> new CheckoutExecutionResult.SellerOrderReference(
                            order.orderId(), order.sellerPartyId(), "order-ref-" + order.sellerPartyId()))
                    .toList();
            if (returnIncomplete) return new CheckoutExecutionResult(List.of(refs.getFirst()));
            return new CheckoutExecutionResult(refs);
        }
    }
}
