package tech.kayys.numou.commerce.marketplace.application;

public final class MarketplaceCheckoutIdempotencyConflictException extends RuntimeException {
    public MarketplaceCheckoutIdempotencyConflictException(String message) {
        super(message);
    }
}
