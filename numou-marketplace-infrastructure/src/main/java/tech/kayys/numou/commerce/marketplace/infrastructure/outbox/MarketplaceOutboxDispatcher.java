package tech.kayys.numou.commerce.marketplace.infrastructure.outbox;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/** One bounded dispatch pass; scheduling and lifecycle belong to the host runtime. */
public final class MarketplaceOutboxDispatcher {
    private final JdbcMarketplaceOutboxStore store;
    private final MarketplaceOutboxPublisher publisher;
    private final Duration leaseDuration;
    private final Duration baseRetryDelay;

    public MarketplaceOutboxDispatcher(JdbcMarketplaceOutboxStore store,
            MarketplaceOutboxPublisher publisher, Duration leaseDuration, Duration baseRetryDelay) {
        this.store = Objects.requireNonNull(store);
        this.publisher = Objects.requireNonNull(publisher);
        this.leaseDuration = Objects.requireNonNull(leaseDuration);
        this.baseRetryDelay = Objects.requireNonNull(baseRetryDelay);
        if (baseRetryDelay.isNegative() || baseRetryDelay.isZero()) throw new IllegalArgumentException("baseRetryDelay must be positive");
    }

    public int dispatchBatch(int limit, Instant now) {
        int delivered = 0;
        for (var event : store.claim(limit, now, leaseDuration)) {
            try {
                publisher.publish(event);
                if (store.markPublished(event.eventId(), event.leaseToken(), Instant.now())) delivered++;
            } catch (Exception failure) {
                int exponent = Math.min(event.attempts(), 10);
                long multiplier = 1L << exponent;
                Duration delay;
                try { delay = baseRetryDelay.multipliedBy(multiplier); }
                catch (ArithmeticException overflow) { delay = Duration.ofHours(6); }
                if (delay.compareTo(Duration.ofHours(6)) > 0) delay = Duration.ofHours(6);
                store.markFailed(event.eventId(), event.leaseToken(), Instant.now().plus(delay),
                        failure.getClass().getSimpleName() + ": " + failure.getMessage());
            }
        }
        return delivered;
    }
}
