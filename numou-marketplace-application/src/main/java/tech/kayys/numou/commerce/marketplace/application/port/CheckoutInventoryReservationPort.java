package tech.kayys.numou.commerce.marketplace.application.port;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Inventory owns availability and reservation state; Marketplace retains only reservation
 * references. Implementations must enforce idempotency within tenant scope: the same
 * tenant + idempotency key + canonical request returns the original reservation, while
 * reuse of that key with a different request is rejected. Persist the key and request
 * fingerprint atomically with the reservation so retries after process failure are safe.
 */
public interface CheckoutInventoryReservationPort {
    Reservation reserve(ReservationRequest request);

    record ReservationRequest(String tenantId, String buyerPartyId, UUID cartId,
                              UUID sellerOrderId, String sellerPartyId, String idempotencyKey,
                              List<ReservationLine> lines) {
        public ReservationRequest { lines = List.copyOf(lines); }
    }

    record ReservationLine(String offeringId, int quantity) { }

    record Reservation(String reservationId, String status, Instant expiresAt) { }
}
