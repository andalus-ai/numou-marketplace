package tech.kayys.numou.commerce.marketplace.contract;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tech.kayys.numou.commerce.marketplace.application.port.CheckoutInventoryReservationPort;

/**
 * Extend this contract in each host Inventory adapter test suite.
 * The supplied adapter must use a durable, tenant-scoped idempotency boundary.
 */
public abstract class CheckoutInventoryReservationContract {
    protected abstract CheckoutInventoryReservationPort inventory();

    protected CheckoutInventoryReservationPort.ReservationRequest reservationRequest(
            String tenantId, String idempotencyKey, int quantity) {
        return new CheckoutInventoryReservationPort.ReservationRequest(
                tenantId, "buyer-contract", UUID.fromString("10000000-0000-0000-0000-000000000001"),
                UUID.fromString("20000000-0000-0000-0000-000000000001"), "seller-contract",
                idempotencyKey, List.of(new CheckoutInventoryReservationPort.ReservationLine(
                        "product-contract", "offering-contract", quantity, "EA")));
    }

    @Test
    void repeatedIdenticalRequestReturnsTheOriginalReservation() {
        var port = inventory();
        var request = reservationRequest("tenant-contract", "inventory-contract-key", 2);

        var first = port.reserve(request);
        var replay = port.reserve(request);

        assertNotNull(first, "Inventory must return a reservation");
        assertNotNull(replay, "an idempotent replay must return the original reservation");
        assertEquals(first.reservationId(), replay.reservationId());
        assertEquals(first.status(), replay.status());
        assertEquals(first.expiresAt(), replay.expiresAt());
    }

    @Test
    void reusingKeyWithChangedPayloadIsRejected() {
        var port = inventory();
        port.reserve(reservationRequest("tenant-contract", "inventory-conflict-key", 2));

        assertThrows(RuntimeException.class, () -> port.reserve(
                reservationRequest("tenant-contract", "inventory-conflict-key", 3)),
                "same tenant/key with a different reservation payload must conflict");
    }
}
