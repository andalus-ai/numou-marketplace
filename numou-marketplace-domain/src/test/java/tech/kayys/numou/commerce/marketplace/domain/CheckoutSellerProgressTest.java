package tech.kayys.numou.commerce.marketplace.domain;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CheckoutSellerProgressTest {
    private final Instant created = Instant.parse("2026-12-29T00:00:00Z");

    private CheckoutSellerProgress quoted() {
        return new CheckoutSellerProgress(UUID.randomUUID(), "tenant-a", UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), "seller-a", "quote-1", null,
                CheckoutSellerProgressStatus.QUOTED, 0, created, created);
    }

    @Test
    void advancesOnlyThroughQuoteReservationAndOrderCheckpoints() {
        var quoted = quoted();
        var reserved = quoted.reserved("reservation-1", created.plusSeconds(1));
        var ordered = reserved.orderCreated(created.plusSeconds(2));

        assertEquals(CheckoutSellerProgressStatus.QUOTED, quoted.status());
        assertEquals(CheckoutSellerProgressStatus.RESERVED, reserved.status());
        assertEquals(CheckoutSellerProgressStatus.ORDER_CREATED, ordered.status());
        assertEquals(2, ordered.version());
        assertEquals("quote-1", ordered.pricingQuoteId());
        assertEquals("reservation-1", ordered.inventoryReservationId());
    }

    @Test
    void rejectsSkippedOrRepeatedTransitionsAndBackwardsTime() {
        var quoted = quoted();
        assertThrows(IllegalStateException.class, () -> quoted.orderCreated(created.plusSeconds(1)));
        var reserved = quoted.reserved("reservation-1", created.plusSeconds(1));
        assertThrows(IllegalStateException.class,
                () -> reserved.reserved("reservation-2", created.plusSeconds(2)));
        assertThrows(IllegalArgumentException.class,
                () -> reserved.orderCreated(created));
    }

    @Test
    void requiresReservationReferenceAfterQuoteCheckpoint() {
        assertThrows(IllegalArgumentException.class, () -> new CheckoutSellerProgress(
                UUID.randomUUID(), "tenant-a", UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "seller-a", "quote-1", null, CheckoutSellerProgressStatus.RESERVED, 1, created, created));
    }
}
