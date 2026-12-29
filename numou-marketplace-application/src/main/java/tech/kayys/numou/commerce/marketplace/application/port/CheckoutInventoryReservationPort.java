package tech.kayys.numou.commerce.marketplace.application.port;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Inventory owns availability and reservation state; Marketplace retains only reservation
 * references. The host adapter resolves each canonical product and UOM to an explicit
 * inventory item and an authorized warehouse; neither choice is inferred by Marketplace.
 * Implementations must enforce idempotency within tenant scope: the same tenant +
 * idempotency key + canonical request returns the original reservation, while reuse of
 * that key with a different request is rejected. Persist the key and request fingerprint
 * atomically with the reservation so retries after process failure are safe.
 */
public interface CheckoutInventoryReservationPort {
    Reservation reserve(ReservationRequest request);

    record ReservationRequest(String tenantId, String buyerPartyId, UUID cartId,
                               UUID sellerOrderId, String sellerPartyId, String idempotencyKey,
                               List<ReservationLine> lines) {
        public ReservationRequest { lines = List.copyOf(lines); }
    }

    /** Product identity and UOM are authoritative quote data; item/warehouse mapping is host-owned. */
    record ReservationLine(String productId, String offeringId, int quantity, String unit) {
        public ReservationLine {
            if (productId == null || productId.isBlank()) throw new IllegalArgumentException("productId is required");
            if (offeringId == null || offeringId.isBlank()) throw new IllegalArgumentException("offeringId is required");
            if (quantity < 1) throw new IllegalArgumentException("quantity must be positive");
            if (unit == null || unit.isBlank()) throw new IllegalArgumentException("unit is required");
            productId = productId.trim();
            offeringId = offeringId.trim();
            unit = unit.trim();
        }
    }

    record Reservation(String reservationId, String status, Instant expiresAt) { }
}
