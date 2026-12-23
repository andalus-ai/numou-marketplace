package tech.kayys.numou.commerce.marketplace.application;

import tech.kayys.numou.commerce.marketplace.application.port.CheckoutExecutionPort;
import tech.kayys.numou.commerce.marketplace.application.port.CheckoutExecutionResult;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceActorContext;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceCartRepository;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceTenantContext;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutPlan;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceCart;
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

        if (cart.status() == tech.kayys.numou.commerce.marketplace.domain.MarketplaceCartStatus.ACTIVE) {
            cart = cart.beginCheckout(now);
            cart = carts.save(cart);
        } else if (cart.status() != tech.kayys.numou.commerce.marketplace.domain.MarketplaceCartStatus.CHECKOUT_PENDING) {
            throw new IllegalStateException("Cart cannot be checked out from " + cart.status());
        }

        CheckoutPlan plan = cart.createCheckoutPlan(sellerPartyId -> stableOrderId(tenantId, cart.id(), sellerPartyId));
        CheckoutExecutionResult result = checkoutExecution.execute(tenantId, buyerPartyId, plan);
        carts.save(cart.completeCheckout(now));
        return result;
    }

    private static UUID stableOrderId(String tenantId, UUID cartId, String sellerPartyId) {
        String key = tenantId + ":" + cartId + ":" + sellerPartyId;
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
    }
}
