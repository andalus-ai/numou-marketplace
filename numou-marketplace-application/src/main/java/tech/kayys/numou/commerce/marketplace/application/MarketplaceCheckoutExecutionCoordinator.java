package tech.kayys.numou.commerce.marketplace.application;

import tech.kayys.numou.commerce.marketplace.application.port.*;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutPlan;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceCartLine;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceOrderLine;
import tech.kayys.numou.commerce.marketplace.domain.SellerOrderDraft;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Coordinates Pricing -> Inventory -> authoritative seller-order creation.
 * It deliberately does not capture payment or compensate uncertain partial execution.
 */
public final class MarketplaceCheckoutExecutionCoordinator implements CheckoutExecutionPort {
    private final CheckoutPricingPort pricing;
    private final CheckoutInventoryReservationPort inventory;
    private final CheckoutSellerOrderPort orders;
    private final Clock clock;

    public MarketplaceCheckoutExecutionCoordinator(CheckoutPricingPort pricing,
            CheckoutInventoryReservationPort inventory, CheckoutSellerOrderPort orders, Clock clock) {
        this.pricing = Objects.requireNonNull(pricing);
        this.inventory = Objects.requireNonNull(inventory);
        this.orders = Objects.requireNonNull(orders);
        this.clock = Objects.requireNonNull(clock);
    }

    @Override
    public CheckoutExecutionResult execute(String tenantId, String buyerPartyId, CheckoutPlan plan) {
        Objects.requireNonNull(plan, "plan");
        if (!plan.tenantId().equals(tenantId) || !plan.buyerPartyId().equals(buyerPartyId))
            throw new SecurityException("checkout plan does not match trusted execution context");

        List<CheckoutPricingPort.CheckoutPriceLineRequest> requested = plan.sellerOrders().stream()
                .flatMap(order -> order.lines().stream())
                .map(line -> new CheckoutPricingPort.CheckoutPriceLineRequest(line.listingId(),
                        line.offeringId(), line.sellerPartyId(), line.priceQuoteId(), line.quantity()))
                .toList();
        CheckoutPricingPort.CheckoutPriceQuote quote = Objects.requireNonNull(
                pricing.resolveQuote(tenantId, buyerPartyId, plan.cartId(), requested),
                "Pricing returned no checkout quote");
        validateQuote(quote, requested);

        Map<UUID, CheckoutPricingPort.PricedCheckoutLine> pricedByListing = new HashMap<>();
        quote.lines().forEach(line -> pricedByListing.put(line.listingId(), line));

        Map<UUID, CheckoutInventoryReservationPort.Reservation> reservations = new HashMap<>();
        for (SellerOrderDraft sellerOrder : plan.sellerOrders()) {
            String reservationKey = idempotencyKey(tenantId, plan.cartId(), sellerOrder.orderId(), "inventory");
            CheckoutInventoryReservationPort.Reservation reservation = Objects.requireNonNull(
                    inventory.reserve(new CheckoutInventoryReservationPort.ReservationRequest(
                            tenantId, buyerPartyId, plan.cartId(), sellerOrder.orderId(),
                            sellerOrder.sellerPartyId(), reservationKey,
                            sellerOrder.lines().stream().map(line ->
                                    new CheckoutInventoryReservationPort.ReservationLine(
                                            pricedByListing.get(line.listingId()).productId(),
                                            line.offeringId(), line.quantity(),
                                            pricedByListing.get(line.listingId()).unit())).toList())),
                    "Inventory returned no reservation");
            if (reservation.reservationId() == null || reservation.reservationId().isBlank()
                    || !"RESERVED".equals(reservation.status())
                    || reservation.expiresAt() == null || !reservation.expiresAt().isAfter(clock.instant()))
                throw new IllegalStateException("Inventory did not confirm the requested reservation");
            reservations.put(sellerOrder.orderId(), reservation);
        }

        List<CheckoutExecutionResult.SellerOrderReference> created = new ArrayList<>();
        for (SellerOrderDraft sellerOrder : plan.sellerOrders()) {
            CheckoutInventoryReservationPort.Reservation reservation = reservations.get(sellerOrder.orderId());
            List<MarketplaceOrderLine> orderLines = sellerOrder.lines().stream().map(cartLine ->
                    toOrderLine(cartLine, pricedByListing.get(cartLine.listingId()), quote.currency())).toList();
            String orderKey = idempotencyKey(tenantId, plan.cartId(), sellerOrder.orderId(), "seller-order");
            CheckoutExecutionResult.SellerOrderReference reference = Objects.requireNonNull(
                    orders.createOrGet(new CheckoutSellerOrderPort.SellerOrderCommand(
                            tenantId, buyerPartyId, plan.cartId(), sellerOrder.orderId(),
                            sellerOrder.sellerPartyId(), orderKey, reservation.reservationId(),
                            quote.quoteId(), quote.currency(), orderLines)),
                    "Order capability returned no seller order reference");
            if (!sellerOrder.orderId().equals(reference.orderId())
                    || !sellerOrder.sellerPartyId().equals(reference.sellerPartyId()))
                throw new IllegalStateException("Order capability returned an unexpected seller order");
            created.add(reference);
        }
        return new CheckoutExecutionResult(created);
    }

    private void validateQuote(CheckoutPricingPort.CheckoutPriceQuote quote,
                               List<CheckoutPricingPort.CheckoutPriceLineRequest> requested) {
        if (quote.quoteId() == null || quote.quoteId().isBlank()
                || quote.currency() == null || !quote.currency().matches("[A-Z]{3}")
                || quote.validUntil() == null || !quote.validUntil().isAfter(clock.instant()))
            throw new IllegalStateException("Pricing quote is missing, expired, or invalid");
        if (quote.lines() == null || quote.lines().size() != requested.size())
            throw new IllegalStateException("Pricing returned an incomplete checkout quote");
        Map<UUID, CheckoutPricingPort.CheckoutPriceLineRequest> expected = new HashMap<>();
        requested.forEach(line -> {
            if (expected.put(line.listingId(), line) != null)
                throw new IllegalStateException("Checkout plan contains duplicate listing references");
        });
        Set<UUID> seen = new HashSet<>();
        for (CheckoutPricingPort.PricedCheckoutLine line : quote.lines()) {
            CheckoutPricingPort.CheckoutPriceLineRequest source = expected.get(line.listingId());
            if (source == null || !seen.add(line.listingId())
                    || !source.offeringId().equals(line.offeringId())
                    || !source.sellerPartyId().equals(line.sellerPartyId())
                    || !source.quoteId().equals(line.priceQuoteId())
                    || line.quantity() == null
                    || BigDecimal.valueOf(source.quantity()).compareTo(line.quantity()) != 0
                    || line.unitPrice() == null || line.unitPrice().signum() < 0
                    || !quote.currency().equals(line.currency())
                    || line.productId() == null || line.productId().isBlank()
                    || line.description() == null || line.description().isBlank()
                    || line.unit() == null || line.unit().isBlank())
                throw new IllegalStateException("Pricing quote does not match the requested cart lines");
        }
    }

    private static MarketplaceOrderLine toOrderLine(MarketplaceCartLine source,
            CheckoutPricingPort.PricedCheckoutLine priced, String currency) {
        if (priced == null) throw new IllegalStateException("Pricing quote omitted a cart line");
        return new MarketplaceOrderLine(source.listingId().toString(), priced.productId(),
                source.offeringId(), source.sellerPartyId(), priced.description(),
                priced.quantity(), priced.unit(), priced.unitPrice(), currency);
    }

    private static String idempotencyKey(String tenantId, UUID cartId, UUID orderId, String operation) {
        return tenantId + ":" + cartId + ":" + orderId + ":" + operation;
    }
}
