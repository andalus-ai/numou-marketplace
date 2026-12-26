package tech.kayys.numou.commerce.marketplace.application.port;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Anti-corruption boundary to Numou Inventory. Stock and reservation state remain Inventory-owned. */
public interface InventoryReservationPort {
    Reservation reserve(ReservationRequest request);
    void release(String tenantId, UUID reservationId, String idempotencyKey);

    record ReservationRequest(String tenantId, String buyerPartyId, String sellerPartyId,
                              UUID checkoutAttemptId, String idempotencyKey,
                              List<ReservationLine> lines, Instant requestedAt) {
        public ReservationRequest {
            tenantId = required(tenantId, "tenantId");
            buyerPartyId = required(buyerPartyId, "buyerPartyId");
            sellerPartyId = required(sellerPartyId, "sellerPartyId");
            Objects.requireNonNull(checkoutAttemptId, "checkoutAttemptId");
            idempotencyKey = required(idempotencyKey, "idempotencyKey");
            lines = List.copyOf(Objects.requireNonNull(lines, "lines"));
            if (lines.isEmpty()) throw new IllegalArgumentException("reservation requires lines");
            Objects.requireNonNull(requestedAt, "requestedAt");
        }
    }

    record ReservationLine(String offeringId, int quantity) {
        public ReservationLine {
            offeringId = required(offeringId, "offeringId");
            if (quantity < 1) throw new IllegalArgumentException("quantity must be positive");
        }
    }

    record Reservation(UUID reservationId, String tenantId, String sellerPartyId,
                       String status, Instant expiresAt) {
        public Reservation {
            Objects.requireNonNull(reservationId, "reservationId");
            tenantId = required(tenantId, "tenantId");
            sellerPartyId = required(sellerPartyId, "sellerPartyId");
            status = required(status, "status");
            Objects.requireNonNull(expiresAt, "expiresAt");
        }
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
        return value.trim();
    }
}
