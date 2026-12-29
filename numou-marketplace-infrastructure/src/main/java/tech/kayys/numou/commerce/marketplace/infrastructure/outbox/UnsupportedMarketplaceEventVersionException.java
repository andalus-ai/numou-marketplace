package tech.kayys.numou.commerce.marketplace.infrastructure.outbox;

/** Signals an unknown event contract or an unsupported future/old schema version. */
public final class UnsupportedMarketplaceEventVersionException extends IllegalArgumentException {
    public UnsupportedMarketplaceEventVersionException(String eventType) {
        super("Unsupported Marketplace event contract: " + eventType);
    }
}
