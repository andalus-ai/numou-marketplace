package tech.kayys.numou.commerce.marketplace.application;

import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceActorContext;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceCartRepository;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceTenantContext;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutPlan;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceCart;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceCartLine;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Tenant/buyer-scoped cart use cases. CHECKOUT_PENDING is committed before a plan is returned. */
public final class MarketplaceCartApplicationService {
    private final MarketplaceCartRepository carts;
    private final MarketplaceTenantContext tenantContext;
    private final MarketplaceActorContext actorContext;
    private final Clock clock;

    public MarketplaceCartApplicationService(MarketplaceCartRepository carts,
            MarketplaceTenantContext tenantContext, MarketplaceActorContext actorContext, Clock clock) {
        this.carts = Objects.requireNonNull(carts);
        this.tenantContext = Objects.requireNonNull(tenantContext);
        this.actorContext = Objects.requireNonNull(actorContext);
        this.clock = Objects.requireNonNull(clock);
    }

    public MarketplaceCart createCart() {
        String tenantId = tenant();
        String buyerId = buyer();
        var now = clock.instant();
        return carts.save(new MarketplaceCart(UUID.randomUUID(), tenantId, buyerId, List.of(),
                tech.kayys.numou.commerce.marketplace.domain.MarketplaceCartStatus.ACTIVE, now, now));
    }

    public MarketplaceCart getCart(UUID cartId) {
        return load(tenant(), buyer(), cartId);
    }

    public MarketplaceCart addLine(UUID cartId, MarketplaceCartLine line) {
        return update(cartId, current -> current.addLine(line, laterThan(current.updatedAt())));
    }

    public MarketplaceCart replaceLine(UUID cartId, MarketplaceCartLine line) {
        return update(cartId, current -> current.replaceLine(line, laterThan(current.updatedAt())));
    }

    public MarketplaceCart changeQuantity(UUID cartId, UUID listingId, int quantity) {
        return update(cartId, current -> current.changeQuantity(listingId, quantity, laterThan(current.updatedAt())));
    }

    public MarketplaceCart removeLine(UUID cartId, UUID listingId) {
        return update(cartId, current -> current.removeLine(listingId, laterThan(current.updatedAt())));
    }

    /**
     * Atomically persists CHECKOUT_PENDING before returning the immutable seller-partition plan.
     * Order IDs are deterministic across retries for the same tenant/cart/seller partition.
     */
    public CheckoutPlan beginCheckout(UUID cartId) {
        return beginCheckout(cartId, null);
    }

    public CheckoutPlan beginCheckout(UUID cartId, String idempotencyKey) {
        String tenantId = tenant();
        String buyerId = buyer();
        MarketplaceCart current = load(tenantId, buyerId, cartId);
        String checkoutKey = optionalCheckoutKey(idempotencyKey);
        MarketplaceCart pending = current.beginCheckout(laterThan(current.updatedAt()), checkoutKey);
        MarketplaceCart saved = carts.save(pending, current.updatedAt());
        return createPlan(saved, tenantId);
    }

    /** Legacy pending carts without an attempt key can still resume through the legacy checkout path. */
    public CheckoutPlan resumeCheckout(UUID cartId) {
        String tenantId = tenant();
        MarketplaceCart pending = load(tenantId, buyer(), cartId);
        if (pending.status() != tech.kayys.numou.commerce.marketplace.domain.MarketplaceCartStatus.CHECKOUT_PENDING
                || pending.checkoutIdempotencyKey() != null)
            throw new IllegalStateException("cart requires its bound checkout idempotency key to resume");
        return createPlan(pending, tenantId);
    }

    /** Resumes a pending attempt only with the idempotency key originally bound to the cart. */
    public CheckoutPlan resumeCheckout(UUID cartId, String idempotencyKey) {
        String tenantId = tenant();
        MarketplaceCart pending = load(tenantId, buyer(), cartId);
        requireMatchingCheckoutKey(pending, idempotencyKey);
        if (pending.status() != tech.kayys.numou.commerce.marketplace.domain.MarketplaceCartStatus.CHECKOUT_PENDING)
            throw new IllegalStateException("only checkout-pending carts can resume checkout");
        return createPlan(pending, tenantId);
    }

    /** Reconstructs a checked-out plan solely to replay its already-completed attempt. */
    public CheckoutPlan replayCheckoutPlan(UUID cartId, String idempotencyKey) {
        String tenantId = tenant();
        MarketplaceCart completed = load(tenantId, buyer(), cartId);
        requireMatchingCheckoutKey(completed, idempotencyKey);
        return completed.createCheckoutPlanForReplay(
                sellerId -> MarketplaceSellerOrderIdFactory.forSeller(tenantId, completed.id(), sellerId));
    }

    /** Call only after the durable checkout attempt has completed successfully; safe to retry. */
    public MarketplaceCart completeCheckout(UUID cartId) {
        String tenantId = tenant();
        MarketplaceCart current = load(tenantId, buyer(), cartId);
        if (current.status() == tech.kayys.numou.commerce.marketplace.domain.MarketplaceCartStatus.CHECKED_OUT)
            return current;
        MarketplaceCart completed = current.completeCheckout(laterThan(current.updatedAt()));
        return carts.save(completed, current.updatedAt());
    }

    private static CheckoutPlan createPlan(MarketplaceCart cart, String tenantId) {
        return cart.createCheckoutPlan(
                sellerId -> MarketplaceSellerOrderIdFactory.forSeller(tenantId, cart.id(), sellerId));
    }

    public MarketplaceCart abandon(UUID cartId) {
        return update(cartId, current -> current.abandon(laterThan(current.updatedAt())));
    }

    private MarketplaceCart update(UUID cartId,
            java.util.function.Function<MarketplaceCart, MarketplaceCart> transition) {
        String tenantId = tenant();
        String buyerId = buyer();
        MarketplaceCart current = load(tenantId, buyerId, cartId);
        MarketplaceCart next = transition.apply(current);
        return carts.save(next, current.updatedAt());
    }

    private MarketplaceCart load(String tenantId, String buyerId, UUID cartId) {
        Objects.requireNonNull(cartId, "cartId is required");
        return carts.findByTenantBuyerAndId(tenantId, buyerId, cartId)
                .orElseThrow(() -> new IllegalArgumentException("Marketplace cart not found"));
    }

    private static String optionalCheckoutKey(String key) {
        if (key == null) return null;
        if (key.isBlank()) throw new IllegalArgumentException("checkout idempotency key cannot be blank");
        String normalized = key.trim();
        if (normalized.length() > 200) throw new IllegalArgumentException("checkout idempotency key cannot exceed 200 characters");
        return normalized;
    }

    private static void requireMatchingCheckoutKey(MarketplaceCart cart, String suppliedKey) {
        String key = optionalCheckoutKey(suppliedKey);
        if (key == null || cart.checkoutIdempotencyKey() == null
                || !cart.checkoutIdempotencyKey().equals(key))
            throw new IllegalArgumentException("checkout idempotency key does not match the cart's bound attempt");
    }

    private Instant laterThan(Instant previous) {
        Instant now = clock.instant();
        Instant candidate = now.isAfter(previous) ? now : previous;
        // PostgreSQL TIMESTAMPTZ stores microsecond precision; CAS timestamps must advance
        // by at least one persisted unit, not merely one nanosecond.
        candidate = candidate.truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        return candidate.isAfter(previous) ? candidate : previous.plusNanos(1_000);
    }

    private String tenant() { return required(tenantContext.requiredTenantId(), "trusted tenant context"); }
    private String buyer() { return required(actorContext.requiredActorPartyId(), "trusted buyer context"); }

    private static String required(String value, String source) {
        if (value == null || value.isBlank()) throw new SecurityException(source + " is missing");
        return value.trim();
    }
}
