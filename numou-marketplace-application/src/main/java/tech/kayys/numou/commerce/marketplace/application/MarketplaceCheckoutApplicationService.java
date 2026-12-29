package tech.kayys.numou.commerce.marketplace.application;

import tech.kayys.numou.commerce.marketplace.application.port.CheckoutExecutionPort;
import tech.kayys.numou.commerce.marketplace.application.port.CheckoutExecutionResult;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceActorContext;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceCartRepository;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceTenantContext;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutPlan;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceCart;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceCartStatus;
import java.util.HashSet;
import java.util.Set;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Coordinates multi-seller checkout without owning order, payment, pricing, or inventory data.
 * The cart is persisted as CHECKOUT_PENDING before execution so retries can resume the same plan.
 */
public final class MarketplaceCheckoutApplicationService {
    private final MarketplaceCartRepository carts;
    private final MarketplaceTenantContext tenantContext;
    private final MarketplaceActorContext actorContext;
    private final CheckoutExecutionPort checkoutExecution;

    public MarketplaceCheckoutApplicationService(MarketplaceCartRepository carts,
            MarketplaceTenantContext tenantContext, MarketplaceActorContext actorContext,
            CheckoutExecutionPort checkoutExecution) {
        this.carts = Objects.requireNonNull(carts);
        this.tenantContext = Objects.requireNonNull(tenantContext);
        this.actorContext = Objects.requireNonNull(actorContext);
        this.checkoutExecution = Objects.requireNonNull(checkoutExecution);
    }

    public CheckoutExecutionResult checkout(UUID cartId, Instant now) {
        Objects.requireNonNull(cartId, "cartId");
        Objects.requireNonNull(now, "now");
        String tenantId = tenantContext.requiredTenantId();
        String buyerPartyId = actorContext.requiredActorPartyId();
        MarketplaceCart cart = carts.findByTenantBuyerAndId(tenantId, buyerPartyId, cartId)
                .orElseThrow(() -> new IllegalArgumentException("Cart not found"));

        if (cart.status() == MarketplaceCartStatus.ACTIVE) {
            MarketplaceCart pending = cart.beginCheckout(laterThan(cart.updatedAt(), now));
            cart = carts.save(pending, cart.updatedAt());
        } else if (cart.status() != MarketplaceCartStatus.CHECKOUT_PENDING) {
            throw new IllegalStateException("Cart cannot be checked out from " + cart.status());
        }

        UUID stableCartId = cart.id();
        CheckoutPlan plan = cart.createCheckoutPlan(sellerPartyId -> stableOrderId(tenantId, stableCartId, sellerPartyId));
        CheckoutExecutionResult result = checkoutExecution.execute(tenantId, buyerPartyId, plan);
        validateResult(plan, result);
        MarketplaceCart completed = cart.completeCheckout(laterThan(cart.updatedAt(), now));
        carts.save(completed, cart.updatedAt());
        return result;
    }

    private static void validateResult(CheckoutPlan plan, CheckoutExecutionResult result) {
        Objects.requireNonNull(result, "checkout execution result");
        if (result.sellerOrders().size() != plan.sellerOrders().size())
            throw new IllegalStateException("checkout execution returned an incomplete seller order set");
        Set<String> expected = new HashSet<>();
        plan.sellerOrders().forEach(order -> expected.add(order.sellerPartyId() + ":" + order.orderId()));
        Set<String> actual = new HashSet<>();
        result.sellerOrders().forEach(order -> actual.add(order.sellerPartyId() + ":" + order.orderId()));
        if (actual.size() != result.sellerOrders().size() || !actual.equals(expected))
            throw new IllegalStateException("checkout execution returned unexpected or duplicate seller orders");
    }

    private static UUID stableOrderId(String tenantId, UUID cartId, String sellerPartyId) {
        String key = "marketplace-seller-order:v1:" + tenantId + ":" + cartId + ":" + sellerPartyId;
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
    }

    private static Instant laterThan(Instant previous, Instant requested) {
        Instant candidate = requested.isAfter(previous) ? requested : previous;
        candidate = candidate.truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        return candidate.isAfter(previous) ? candidate : previous.plusNanos(1_000);
    }
}
