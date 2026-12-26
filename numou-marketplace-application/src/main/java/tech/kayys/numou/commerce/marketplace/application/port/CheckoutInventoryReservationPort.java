package tech.kayys.numou.commerce.marketplace.application.port;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Inventory owns availability and reservation state; Marketplace retains only reservation references. */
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
