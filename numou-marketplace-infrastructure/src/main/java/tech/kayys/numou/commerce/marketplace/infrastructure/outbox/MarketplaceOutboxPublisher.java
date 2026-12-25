package tech.kayys.numou.commerce.marketplace.infrastructure.outbox;

@FunctionalInterface
public interface MarketplaceOutboxPublisher {
    /** Implementations must be idempotent by eventId because delivery is at-least-once. */
    void publish(JdbcMarketplaceOutboxStore.ClaimedEvent event) throws Exception;
}
