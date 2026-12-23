package tech.kayys.numou.commerce.marketplace.domain;

/** Lifecycle of a buyer's marketplace cart. */
public enum MarketplaceCartStatus {
    ACTIVE,
    CHECKOUT_PENDING,
    CHECKED_OUT,
    ABANDONED
}
