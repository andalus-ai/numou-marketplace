package tech.kayys.numou.commerce.marketplace.application;

import tech.kayys.numou.commerce.marketplace.application.port.*;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutPlan;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutSellerProgress;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutSellerProgressStatus;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceCartLine;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceOrderLine;
import tech.kayys.numou.commerce.marketplace.domain.SellerOrderDraft;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Coordinates Pricing -> Inventory -> authoritative seller-order creation.
 * It deliberately does not capture payment or compensate uncertain partial execution.
 */
public final class MarketplaceCheckoutExecutionCoordinator implements CheckoutExecutionPort {
    private final CheckoutPricingPort pricing;
    private final CheckoutInventoryReservationPort inventory;
    private final CheckoutSellerOrderPort orders;
    private final Clock clock;
    private final CheckoutSellerProgressRepository sellerProgress;

    public MarketplaceCheckoutExecutionCoordinator(CheckoutPricingPort pricing,
            CheckoutInventoryReservationPort inventory, CheckoutSellerOrderPort orders, Clock clock) {
        this.pricing = Objects.requireNonNull(pricing);
        this.inventory = Objects.requireNonNull(inventory);
        this.orders = Objects.requireNonNull(orders);
        this.clock = Objects.requireNonNull(clock);
        this.sellerProgress = null;
    }

    /** Durable composition: requires a lease-fenced seller checkpoint repository. */
    public MarketplaceCheckoutExecutionCoordinator(CheckoutPricingPort pricing,
            CheckoutInventoryReservationPort inventory, CheckoutSellerOrderPort orders, Clock clock,
            CheckoutSellerProgressRepository sellerProgress) {
        this.pricing = Objects.requireNonNull(pricing);
        this.inventory = Objects.requireNonNull(inventory);
        this.orders = Objects.requireNonNull(orders);
        this.clock = Objects.requireNonNull(clock);
        this.sellerProgress = Objects.requireNonNull(sellerProgress);
    }

    @Override
    public CheckoutExecutionResult execute(String tenantId, String buyerPartyId, CheckoutPlan plan) {
        Objects.requireNonNull(plan, "plan");
        if (!plan.tenantId().equals(tenantId) || !plan.buyerPartyId().equals(buyerPartyId))
            throw new SecurityException("checkout plan does not match trusted execution context");

        List<CheckoutPricingPort.CheckoutPriceLineRequest> requested = plan.sellerOrders().stream()
                .flatMap(order -> order.lines().stream())
                .map(line -> new CheckoutPricingPort.CheckoutPriceLineRequest(line.listingId(),
                        line.offeringId(), line.sellerPartyId(), line.priceQuoteId(), line.quantity(), line.configurationRef()))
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


    /**
     * Durable attempt-aware execution. Every external step has a stable attempt-scoped
     * idempotency key; local checkpoints are advanced only under the current worker lease.
     */
    @Override
    public CheckoutExecutionResult execute(String tenantId, String buyerPartyId, CheckoutPlan plan,
                                            UUID checkoutAttemptId, UUID leaseToken) {
        if (sellerProgress == null)
            throw new IllegalStateException("durable checkout execution requires CheckoutSellerProgressRepository");
        Objects.requireNonNull(checkoutAttemptId, "checkoutAttemptId");
        Objects.requireNonNull(leaseToken, "leaseToken");
        Objects.requireNonNull(plan, "plan");
        if (!plan.tenantId().equals(tenantId) || !plan.buyerPartyId().equals(buyerPartyId))
            throw new SecurityException("checkout plan does not match trusted execution context");

        List<CheckoutPricingPort.CheckoutPriceLineRequest> requested = plan.sellerOrders().stream()
                .flatMap(order -> order.lines().stream())
                .map(line -> new CheckoutPricingPort.CheckoutPriceLineRequest(line.listingId(),
                        line.offeringId(), line.sellerPartyId(), line.priceQuoteId(), line.quantity(), line.configurationRef()))
                .toList();

        List<CheckoutSellerProgress> existing = sellerProgress.findByAttempt(tenantId, checkoutAttemptId);
        String persistedQuoteId = existing.stream().map(CheckoutSellerProgress::pricingQuoteId)
                .distinct().reduce((a, b) -> {
                    throw new IllegalStateException("seller checkpoints disagree on the Pricing quote identity");
                }).orElse(null);
        CheckoutPricingPort.CheckoutPriceQuote quote;
        if (persistedQuoteId != null) {
            quote = pricing.findQuote(tenantId, buyerPartyId, persistedQuoteId)
                    .orElseThrow(() -> new IllegalStateException(
                            "Pricing cannot retrieve the immutable quote referenced by seller progress"));
        } else {
            quote = pricing.resolveOrGetQuote(tenantId, buyerPartyId, plan.cartId(), checkoutAttemptId,
                    attemptKey(tenantId, checkoutAttemptId, null, "pricing-quote"), requested);
        }
        final CheckoutPricingPort.CheckoutPriceQuote acceptedQuote =
                Objects.requireNonNull(quote, "Pricing returned no checkout quote");
        validateQuote(acceptedQuote, requested);

        Map<UUID, CheckoutPricingPort.PricedCheckoutLine> pricedByListing = new HashMap<>();
        acceptedQuote.lines().forEach(line -> pricedByListing.put(line.listingId(), line));
        Map<UUID, CheckoutSellerProgress> bySellerOrder = new HashMap<>();
        existing.forEach(progress -> {
            if (bySellerOrder.put(progress.sellerOrderId(), progress) != null)
                throw new IllegalStateException("duplicate seller progress checkpoint for one order");
        });
        Set<UUID> plannedSellerOrders = plan.sellerOrders().stream()
                .map(SellerOrderDraft::orderId).collect(java.util.stream.Collectors.toSet());
        if (!plannedSellerOrders.containsAll(bySellerOrder.keySet()))
            throw new IllegalStateException("seller progress contains an order outside the immutable checkout plan");

        List<CheckoutExecutionResult.SellerOrderReference> created = new ArrayList<>();
        for (SellerOrderDraft sellerOrder : plan.sellerOrders()) {
            CheckoutSellerProgress progress = bySellerOrder.get(sellerOrder.orderId());
            if (progress == null) {
                Instant createdAt = clock.instant();
                UUID progressId = UUID.nameUUIDFromBytes((checkoutAttemptId + ":" + sellerOrder.orderId())
                        .getBytes(StandardCharsets.UTF_8));
                CheckoutSellerProgress proposed = new CheckoutSellerProgress(progressId, tenantId,
                        checkoutAttemptId, plan.cartId(), sellerOrder.orderId(), sellerOrder.sellerPartyId(),
                        acceptedQuote.quoteId(), null, CheckoutSellerProgressStatus.QUOTED, 0, createdAt, createdAt);
                progress = sellerProgress.createOrLoad(proposed);
            }
            validateProgressBinding(progress, tenantId, checkoutAttemptId, plan, sellerOrder, acceptedQuote.quoteId());

            if (progress.status() == CheckoutSellerProgressStatus.QUOTED) {
                String reservationKey = attemptKey(tenantId, checkoutAttemptId, sellerOrder.orderId(), "inventory");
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
                validateReservation(reservation);
                CheckoutSellerProgress reserved = progress.reserved(
                        reservation.reservationId(), laterThan(progress.updatedAt()));
                progress = sellerProgress.saveUnderLease(reserved, progress.version(),
                        leaseToken, clock.instant());
            }

            List<MarketplaceOrderLine> orderLines = sellerOrder.lines().stream().map(cartLine ->
                    toOrderLine(cartLine, pricedByListing.get(cartLine.listingId()), acceptedQuote.currency())).toList();
            String orderKey = attemptKey(tenantId, checkoutAttemptId, sellerOrder.orderId(), "seller-order");
            CheckoutExecutionResult.SellerOrderReference reference = Objects.requireNonNull(
                    orders.createOrGet(new CheckoutSellerOrderPort.SellerOrderCommand(
                            tenantId, buyerPartyId, plan.cartId(), sellerOrder.orderId(),
                            sellerOrder.sellerPartyId(), orderKey, progress.inventoryReservationId(),
                            acceptedQuote.quoteId(), acceptedQuote.currency(), orderLines)),
                    "Order capability returned no seller order reference");
            if (!sellerOrder.orderId().equals(reference.orderId())
                    || !sellerOrder.sellerPartyId().equals(reference.sellerPartyId()))
                throw new IllegalStateException("Order capability returned an unexpected seller order");

            if (progress.status() == CheckoutSellerProgressStatus.RESERVED) {
                CheckoutSellerProgress ordered = progress.orderCreated(laterThan(progress.updatedAt()));
                sellerProgress.saveUnderLease(ordered, progress.version(), leaseToken, clock.instant());
            }
            created.add(reference);
        }
        return new CheckoutExecutionResult(created);
    }

    private void validateProgressBinding(CheckoutSellerProgress progress, String tenantId,
            UUID attemptId, CheckoutPlan plan, SellerOrderDraft sellerOrder, String quoteId) {
        if (!progress.tenantId().equals(tenantId) || !progress.checkoutAttemptId().equals(attemptId)
                || !progress.cartId().equals(plan.cartId())
                || !progress.sellerOrderId().equals(sellerOrder.orderId())
                || !progress.sellerPartyId().equals(sellerOrder.sellerPartyId())
                || !progress.pricingQuoteId().equals(quoteId))
            throw new IllegalStateException("persisted seller progress does not match the immutable checkout snapshot");
    }

    private void validateReservation(CheckoutInventoryReservationPort.Reservation reservation) {
        if (reservation.reservationId() == null || reservation.reservationId().isBlank()
                || !"RESERVED".equals(reservation.status()) || reservation.expiresAt() == null
                || !reservation.expiresAt().isAfter(clock.instant()))
            throw new IllegalStateException("Inventory did not confirm an active reservation");
    }

    private Instant laterThan(Instant previous) {
        Instant now = clock.instant();
        Instant candidate = (now.isAfter(previous) ? now : previous)
                .truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        return candidate.isAfter(previous) ? candidate : previous.plusNanos(1_000);
    }

    private static String attemptKey(String tenantId, UUID attemptId, UUID sellerOrderId, String operation) {
        String material = "marketplace-checkout:v1|" + tenantId + "|" + attemptId + "|"
                + (sellerOrderId == null ? "checkout" : sellerOrderId) + "|" + operation;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(material.getBytes(StandardCharsets.UTF_8));
            return "marketplace-checkout-v1-" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required by the Java runtime", impossible);
        }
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
                    || !Objects.equals(source.configurationRef(), line.configurationRef())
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
                priced.quantity(), priced.unit(), priced.unitPrice(), currency, priced.configurationRef());
    }

    private static String idempotencyKey(String tenantId, UUID cartId, UUID orderId, String operation) {
        return tenantId + ":" + cartId + ":" + orderId + ":" + operation;
    }
}
