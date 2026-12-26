package tech.kayys.numou.commerce.marketplace.application;

import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceActorContext;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceOrderAuthorization;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceOrderRepository;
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
    private final MarketplaceOrderAuthorization authorization;
    private final MarketplaceTenantContext tenantContext;
    private final MarketplaceActorContext actorContext;
    private final Clock clock;

    public MarketplaceOrderApplicationService(MarketplaceOrderRepository orders,
            MarketplaceOrderAuthorization authorization, MarketplaceTenantContext tenantContext,
            MarketplaceActorContext actorContext, Clock clock) {
        this.orders = Objects.requireNonNull(orders);
        this.authorization = Objects.requireNonNull(authorization);
        this.tenantContext = Objects.requireNonNull(tenantContext);
        this.actorContext = Objects.requireNonNull(actorContext);
        this.clock = Objects.requireNonNull(clock);
    }

    public MarketplaceOrder create(String idempotencyKey, List<MarketplaceOrderLine> lines, String currency) {
        return createProposed(UUID.randomUUID(), null, null, idempotencyKey, lines, currency, null, null);
    }

    /**
     * Creates or retrieves the deterministic seller order proposed by a durable checkout attempt.
     * Expected tenant and buyer values are checked against authenticated contexts; they are not trusted
     * as authority. Quote and reservation references are included in the idempotency fingerprint.
     */
    public MarketplaceOrder createForCheckout(String expectedTenantId, String expectedBuyerPartyId,
            UUID plannedOrderId, String idempotencyKey, List<MarketplaceOrderLine> lines,
            String currency, String pricingQuoteId, String inventoryReservationId) {
        Objects.requireNonNull(plannedOrderId, "plannedOrderId is required");
        if (pricingQuoteId == null || pricingQuoteId.isBlank())
            throw new IllegalArgumentException("pricingQuoteId is required for checkout orders");
        if (inventoryReservationId == null || inventoryReservationId.isBlank())
            throw new IllegalArgumentException("inventoryReservationId is required for checkout orders");
        return createProposed(plannedOrderId, expectedTenantId, expectedBuyerPartyId,
                idempotencyKey, lines, currency, pricingQuoteId, inventoryReservationId);
    }

    private MarketplaceOrder createProposed(UUID proposedOrderId, String expectedTenantId,
            String expectedBuyerPartyId, String idempotencyKey, List<MarketplaceOrderLine> lines,
            String currency, String pricingQuoteId, String inventoryReservationId) {
        Objects.requireNonNull(lines, "lines are required");
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 200)
            throw new IllegalArgumentException("idempotencyKey must contain 1 to 200 characters");
        if (lines.isEmpty()) throw new IllegalArgumentException("Order must contain at least one line");
        String tenantId = required(tenantContext.requiredTenantId(), "trusted tenant context");
        String actorId = required(actorContext.requiredActorPartyId(), "trusted actor context");
        if (expectedTenantId != null && !tenantId.equals(expectedTenantId))
            throw new SecurityException("Checkout tenant does not match trusted tenant context");
        if (expectedBuyerPartyId != null && !actorId.equals(expectedBuyerPartyId))
            throw new SecurityException("Checkout buyer does not match authenticated actor context");
        String seller = lines.get(0).sellerId();
        if (lines.stream().anyMatch(line -> !seller.equals(line.sellerId())))
            throw new IllegalArgumentException("A marketplace order must contain lines from exactly one seller");
        MarketplaceOrder proposed = pricingQuoteId == null
                ? MarketplaceOrder.create(proposedOrderId, tenantId, actorId, lines, currency, clock.instant())
                : MarketplaceOrder.createForCheckout(proposedOrderId, tenantId, actorId, lines, currency,
                        clock.instant(), pricingQuoteId, inventoryReservationId);
        authorization.requireBuyer(tenantId, actorId, proposed);
        String fingerprint = MarketplaceOrderRequestFingerprint.calculate(
                tenantId, actorId, currency, lines, pricingQuoteId, inventoryReservationId);
        return orders.createOrGet(tenantId, idempotencyKey, fingerprint, proposed);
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
