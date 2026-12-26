package tech.kayys.numou.commerce.marketplace.application;

import tech.kayys.numou.commerce.marketplace.application.port.CheckoutPreparationResult;
import tech.kayys.numou.commerce.marketplace.application.port.InventoryReservationPort;
import tech.kayys.numou.commerce.marketplace.application.port.PricingQuoteValidationPort;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutPlan;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceCartLine;
import tech.kayys.numou.commerce.marketplace.domain.SellerOrderDraft;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Validates Pricing-owned quotes and obtains Inventory-owned reservations before order creation.
 * Every downstream call is keyed by the durable checkout attempt so retries return the same
 * quote/reservation outcome. Reservation compensation is best-effort; recovery must reconcile
 * by idempotency key if the process stops before compensation completes.
 */
public final class MarketplaceCheckoutPreparationService {
    private final PricingQuoteValidationPort pricing;
    private final InventoryReservationPort inventory;

    public MarketplaceCheckoutPreparationService(PricingQuoteValidationPort pricing,
                                                   InventoryReservationPort inventory) {
        this.pricing = Objects.requireNonNull(pricing);
        this.inventory = Objects.requireNonNull(inventory);
    }

    public CheckoutPreparationResult prepare(String tenantId, String buyerPartyId, UUID checkoutAttemptId,
                                             CheckoutPlan plan, Instant now) {
        tenantId = required(tenantId, "tenantId");
        buyerPartyId = required(buyerPartyId, "buyerPartyId");
        Objects.requireNonNull(checkoutAttemptId, "checkoutAttemptId");
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(now, "now");
        if (!tenantId.equals(plan.tenantId()) || !buyerPartyId.equals(plan.buyerPartyId()))
            throw new SecurityException("checkout plan does not match trusted tenant and buyer context");

        List<CheckoutPreparationResult.ValidatedQuoteReference> quotes = new ArrayList<>();
        for (SellerOrderDraft sellerOrder : plan.sellerOrders()) {
            for (MarketplaceCartLine line : sellerOrder.lines()) {
                var quote = pricing.validate(new PricingQuoteValidationPort.QuoteValidationRequest(
                        tenantId, buyerPartyId, sellerOrder.sellerPartyId(), line.priceQuoteId(),
                        line.offeringId(), line.quantity(), now));
                if (!quote.quoteId().equals(line.priceQuoteId())
                        || !quote.sellerPartyId().equals(sellerOrder.sellerPartyId())
                        || !quote.offeringId().equals(line.offeringId())
                        || quote.quantity() != line.quantity()
                        || !quote.validUntil().isAfter(now))
                    throw new IllegalStateException("Pricing returned a mismatched, expired, or invalid quote");
                quotes.add(new CheckoutPreparationResult.ValidatedQuoteReference(
                        quote.quoteId(), quote.sellerPartyId(), quote.offeringId(), quote.quantity(),
                        quote.quoteVersion(), quote.validUntil()));
            }
        }

        List<InventoryReservationPort.Reservation> acquired = new ArrayList<>();
        try {
            List<CheckoutPreparationResult.InventoryReservationReference> reservationRefs = new ArrayList<>();
            for (SellerOrderDraft sellerOrder : plan.sellerOrders()) {
                String reservationKey = reservationKey(checkoutAttemptId, sellerOrder.sellerPartyId());
                List<InventoryReservationPort.ReservationLine> lines = sellerOrder.lines().stream()
                        .map(line -> new InventoryReservationPort.ReservationLine(line.offeringId(), line.quantity()))
                        .toList();
                var reservation = inventory.reserve(new InventoryReservationPort.ReservationRequest(
                        tenantId, buyerPartyId, sellerOrder.sellerPartyId(), checkoutAttemptId,
                        reservationKey, lines, now));
                if (!reservation.tenantId().equals(tenantId)
                        || !reservation.sellerPartyId().equals(sellerOrder.sellerPartyId())
                        || !"ACTIVE".equals(reservation.status())
                        || !reservation.expiresAt().isAfter(now))
                    throw new IllegalStateException("Inventory returned a mismatched, inactive, or expired reservation");
                acquired.add(reservation);
                reservationRefs.add(new CheckoutPreparationResult.InventoryReservationReference(
                        reservation.reservationId(), reservation.sellerPartyId(),
                        reservation.status(), reservation.expiresAt()));
            }
            return new CheckoutPreparationResult(quotes, reservationRefs);
        } catch (RuntimeException failure) {
            for (int i = acquired.size() - 1; i >= 0; i--) {
                InventoryReservationPort.Reservation reservation = acquired.get(i);
                try {
                    inventory.release(tenantId, reservation.reservationId(),
                            reservationKey(checkoutAttemptId, reservation.sellerPartyId()));
                } catch (RuntimeException compensationFailure) {
                    failure.addSuppressed(compensationFailure);
                }
            }
            throw failure;
        }
    }

    private static String reservationKey(UUID attemptId, String sellerPartyId) {
        String value = attemptId + ":" + sellerPartyId;
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
        return value.trim();
    }
}
