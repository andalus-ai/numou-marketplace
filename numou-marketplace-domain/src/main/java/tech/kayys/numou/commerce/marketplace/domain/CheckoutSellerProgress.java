package tech.kayys.numou.commerce.marketplace.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Durable orchestration references for one seller partition. Pricing, Inventory, and
 * Marketplace Order remain authoritative for their own aggregates; this record stores
 * only the references needed to resume an attempt safely.
 */
public record CheckoutSellerProgress(
        UUID id,
        String tenantId,
        UUID checkoutAttemptId,
        UUID cartId,
        UUID sellerOrderId,
        String sellerPartyId,
        String pricingQuoteId,
        String inventoryReservationId,
        CheckoutSellerProgressStatus status,
        long version,
        Instant createdAt,
        Instant updatedAt) {

    public CheckoutSellerProgress {
        Objects.requireNonNull(id, "id");
        tenantId = required(tenantId, "tenantId");
        Objects.requireNonNull(checkoutAttemptId, "checkoutAttemptId");
        Objects.requireNonNull(cartId, "cartId");
        Objects.requireNonNull(sellerOrderId, "sellerOrderId");
        sellerPartyId = required(sellerPartyId, "sellerPartyId");
        pricingQuoteId = required(pricingQuoteId, "pricingQuoteId");
        Objects.requireNonNull(status, "status");
        if (version < 0) throw new IllegalArgumentException("version cannot be negative");
        if (status == CheckoutSellerProgressStatus.QUOTED && inventoryReservationId != null)
            throw new IllegalArgumentException("quoted progress cannot contain a reservation");
        if (status != CheckoutSellerProgressStatus.QUOTED)
            inventoryReservationId = required(inventoryReservationId, "inventoryReservationId");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (updatedAt.isBefore(createdAt))
            throw new IllegalArgumentException("updatedAt cannot precede createdAt");
    }

    public CheckoutSellerProgress reserved(String reservationId, Instant at) {
        if (status != CheckoutSellerProgressStatus.QUOTED)
            throw new IllegalStateException("reservation can only follow quote checkpoint");
        Instant time = validTime(at);
        return new CheckoutSellerProgress(id, tenantId, checkoutAttemptId, cartId, sellerOrderId,
                sellerPartyId, pricingQuoteId, required(reservationId, "inventoryReservationId"),
                CheckoutSellerProgressStatus.RESERVED, version + 1, createdAt, time);
    }

    public CheckoutSellerProgress orderCreated(Instant at) {
        if (status != CheckoutSellerProgressStatus.RESERVED)
            throw new IllegalStateException("seller order can only follow reservation checkpoint");
        return new CheckoutSellerProgress(id, tenantId, checkoutAttemptId, cartId, sellerOrderId,
                sellerPartyId, pricingQuoteId, inventoryReservationId,
                CheckoutSellerProgressStatus.ORDER_CREATED, version + 1, createdAt, validTime(at));
    }

    private Instant validTime(Instant at) {
        Objects.requireNonNull(at, "at");
        if (at.isBefore(updatedAt)) throw new IllegalArgumentException("transition time cannot move backwards");
        return at;
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
        return value.trim();
    }
}
