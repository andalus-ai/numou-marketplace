package tech.kayys.numou.commerce.marketplace.domain;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class CheckoutAttemptTest {
    private final Instant now = Instant.parse("2026-01-01T00:00:00Z");

    private CheckoutAttempt attempt() {
        return new CheckoutAttempt(UUID.randomUUID(), "tenant-a", "buyer-a", UUID.randomUUID(),
                "request-123", "{\"cartId\":\"cart\"}", CheckoutAttemptStatus.STARTED,
                0, null, null, null, now, now);
    }

    @Test
    void checkoutAttemptMovesThroughDurableStatesWithMonotonicVersions() {
        CheckoutAttempt started = attempt();
        CheckoutAttempt ordersCreated = started.ordersCreated(now.plusSeconds(1));
        CheckoutAttempt completed = ordersCreated.complete("{\"orders\":[]}", now.plusSeconds(2));

        assertEquals(1, ordersCreated.version());
        assertEquals(CheckoutAttemptStatus.ORDERS_CREATED, ordersCreated.status());
        assertEquals(2, completed.version());
        assertEquals(CheckoutAttemptStatus.COMPLETED, completed.status());
        assertThrows(IllegalStateException.class, () -> completed.fail("BROKER", "late failure", now.plusSeconds(3)));
    }

    @Test
    void failedAttemptCanRetryWithoutChangingItsIdempotencyIdentity() {
        CheckoutAttempt started = attempt();
        CheckoutAttempt failed = started.fail("TEMPORARY", "try later", now.plusSeconds(1));
        CheckoutAttempt retried = failed.retry(now.plusSeconds(2));

        assertEquals(started.id(), retried.id());
        assertEquals(started.idempotencyKey(), retried.idempotencyKey());
        assertEquals(2, retried.version());
        assertEquals(CheckoutAttemptStatus.STARTED, retried.status());
    }

    @Test
    void completedAttemptRequiresResultAndFailureRequiresCode() {
        assertThrows(IllegalArgumentException.class, () -> new CheckoutAttempt(
                UUID.randomUUID(), "tenant", "buyer", UUID.randomUUID(), "key", "{}", 
                CheckoutAttemptStatus.COMPLETED, 0, null, null, null, now, now));
        assertThrows(IllegalArgumentException.class, () -> new CheckoutAttempt(
                UUID.randomUUID(), "tenant", "buyer", UUID.randomUUID(), "key", "{}", 
                CheckoutAttemptStatus.FAILED, 0, null, null, null, now, now));
    }
}
