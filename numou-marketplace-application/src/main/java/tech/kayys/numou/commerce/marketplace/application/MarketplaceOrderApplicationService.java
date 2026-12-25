package tech.kayys.numou.commerce.marketplace.application;

import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceActorContext;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceOrderAuthorization;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceOrderRepository;
import tech.kayys.numou.commerce.marketplace.application.port.IdempotentMarketplaceOrderRepository;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceTenantContext;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceOrder;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceOrderLine;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Use cases derive tenant and actor from authenticated execution context, never request parameters. */
public final class MarketplaceOrderApplicationService {
    private final MarketplaceOrderRepository orders;
    private final IdempotentMarketplaceOrderRepository idempotentOrders;
    private final MarketplaceOrderAuthorization authorization;
    private final MarketplaceTenantContext tenantContext;
    private final MarketplaceActorContext actorContext;
    private final Clock clock;

    public MarketplaceOrderApplicationService(MarketplaceOrderRepository orders,
            IdempotentMarketplaceOrderRepository idempotentOrders,
            MarketplaceOrderAuthorization authorization, MarketplaceTenantContext tenantContext,
            MarketplaceActorContext actorContext, Clock clock) {
        this.orders = Objects.requireNonNull(orders);
        this.idempotentOrders = Objects.requireNonNull(idempotentOrders);
        this.authorization = Objects.requireNonNull(authorization);
        this.tenantContext = Objects.requireNonNull(tenantContext);
        this.actorContext = Objects.requireNonNull(actorContext);
        this.clock = Objects.requireNonNull(clock);
    }

    public MarketplaceOrder create(String idempotencyKey, List<MarketplaceOrderLine> lines, String currency) {
        Objects.requireNonNull(lines, "lines are required");
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 200)
            throw new IllegalArgumentException("idempotencyKey must contain 1 to 200 characters");
        if (lines.isEmpty()) throw new IllegalArgumentException("Order must contain at least one line");
        String tenantId = required(tenantContext.requiredTenantId(), "trusted tenant context");
        String actorId = required(actorContext.requiredActorPartyId(), "trusted actor context");
        String seller = lines.get(0).sellerId();
        if (lines.stream().anyMatch(line -> !seller.equals(line.sellerId())))
            throw new IllegalArgumentException("A marketplace order must contain lines from exactly one seller");
        MarketplaceOrder proposed = MarketplaceOrder.create(UUID.randomUUID(), tenantId, actorId,
                lines, currency, clock.instant());
        authorization.requireBuyer(tenantId, actorId, proposed);
        String fingerprint = MarketplaceOrderRequestFingerprint.calculate(tenantId, actorId, currency, lines);
        return idempotentOrders.createOrGet(tenantId, idempotencyKey, fingerprint, proposed);
    }

    public MarketplaceOrder submit(UUID id) {
        String tenantId = tenant();
        String actorId = actor();
        MarketplaceOrder current = load(tenantId, id);
        authorization.requireBuyer(tenantId, actorId, current);
        return transition(tenantId, current, current.submit(clock.instant()));
    }

    public MarketplaceOrder sellerAccept(String sellerId, UUID id) {
        String tenantId = tenant();
        String actorId = actor();
        MarketplaceOrder current = load(tenantId, id);
        requireOrderSeller(current, sellerId);
        authorization.requireSeller(tenantId, actorId, sellerId, current);
        return transition(tenantId, current, current.sellerAccept(clock.instant()));
    }

    public MarketplaceOrder sellerReject(String sellerId, UUID id) {
        String tenantId = tenant();
        String actorId = actor();
        MarketplaceOrder current = load(tenantId, id);
        requireOrderSeller(current, sellerId);
        authorization.requireSeller(tenantId, actorId, sellerId, current);
        return transition(tenantId, current, current.sellerReject(clock.instant()));
    }

    public MarketplaceOrder cancel(UUID id, String reason) {
        String tenantId = tenant();
        String actorId = actor();
        MarketplaceOrder current = load(tenantId, id);
        authorization.requireBuyer(tenantId, actorId, current);
        return transition(tenantId, current, current.cancel(reason, clock.instant()));
    }

    public MarketplaceOrder requestFulfillment(UUID id) {
        String tenantId = tenant();
        String actorId = actor();
        MarketplaceOrder current = load(tenantId, id);
        authorization.requireFulfillmentOperator(tenantId, actorId, current);
        return transition(tenantId, current, current.requestFulfillment(clock.instant()));
    }

    public MarketplaceOrder complete(UUID id) {
        String tenantId = tenant();
        String actorId = actor();
        MarketplaceOrder current = load(tenantId, id);
        authorization.requireFulfillmentOperator(tenantId, actorId, current);
        return transition(tenantId, current, current.complete(clock.instant()));
    }

    private String tenant() { return required(tenantContext.requiredTenantId(), "trusted tenant context"); }
    private String actor() { return required(actorContext.requiredActorPartyId(), "trusted actor context"); }
    private static String required(String value, String source) {
        if (value == null || value.isBlank()) throw new SecurityException(source + " is missing");
        return value.trim();
    }
    private static void requireOrderSeller(MarketplaceOrder order, String sellerId) {
        if (sellerId == null || sellerId.isBlank()
                || order.lines().stream().anyMatch(line -> !sellerId.equals(line.sellerId())))
            throw new SecurityException("Seller is not responsible for every line in this order");
    }
    private MarketplaceOrder load(String tenantId, UUID id) {
        Objects.requireNonNull(id, "orderId is required");
        return orders.findByTenantAndId(tenantId, id)
                .orElseThrow(() -> new IllegalArgumentException("Marketplace order not found"));
    }
    private MarketplaceOrder transition(String tenantId, MarketplaceOrder current, MarketplaceOrder next) {
        if (!orders.replaceIfCurrentStatus(tenantId, current.id(), current.status(), next))
            throw new MarketplaceOrderConcurrentModificationException(
                    "Marketplace order changed concurrently; reload before retrying");
        return next;
    }
}
