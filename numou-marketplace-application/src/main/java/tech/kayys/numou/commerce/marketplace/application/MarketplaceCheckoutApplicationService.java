package tech.kayys.numou.commerce.marketplace.application;

import tech.kayys.numou.commerce.marketplace.application.port.CheckoutExecutionPort;
import tech.kayys.numou.commerce.marketplace.application.port.CheckoutExecutionResult;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceActorContext;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceCartRepository;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceTenantContext;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutPlan;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceCart;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceCartStatus;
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
        CheckoutPlan plan = cart.createCheckoutPlan(
                sellerPartyId -> MarketplaceSellerOrderIdFactory.forSeller(tenantId, stableCartId, sellerPartyId));
        CheckoutExecutionResult result = checkoutExecution.execute(tenantId, buyerPartyId, plan);
        MarketplaceCheckoutResultValidator.validate(plan, result);
        MarketplaceCart completed = cart.completeCheckout(laterThan(cart.updatedAt(), now));
        carts.save(completed, cart.updatedAt());
        return result;
    }

    private static Instant laterThan(Instant previous, Instant requested) {
        Instant candidate = requested.isAfter(previous) ? requested : previous;
        candidate = candidate.truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        return candidate.isAfter(previous) ? candidate : previous.plusNanos(1_000);
    }
}
