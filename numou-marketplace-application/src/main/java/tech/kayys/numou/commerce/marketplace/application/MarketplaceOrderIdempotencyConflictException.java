package tech.kayys.numou.commerce.marketplace.application;

public final class MarketplaceOrderIdempotencyConflictException extends RuntimeException {
    public MarketplaceOrderIdempotencyConflictException(String message) { super(message); }
}
