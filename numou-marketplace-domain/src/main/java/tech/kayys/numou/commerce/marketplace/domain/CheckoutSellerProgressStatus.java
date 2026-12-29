package tech.kayys.numou.commerce.marketplace.domain;

/** Monotonic, durable checkpoints for one seller partition of a checkout attempt. */
public enum CheckoutSellerProgressStatus {
    QUOTED,
    RESERVED,
    ORDER_CREATED
}
