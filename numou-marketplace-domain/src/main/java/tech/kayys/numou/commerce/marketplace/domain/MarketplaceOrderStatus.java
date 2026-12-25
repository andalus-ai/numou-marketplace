package tech.kayys.numou.commerce.marketplace.domain;

/** Commercial order lifecycle; never use this as payment, stock or shipment status. */
public enum MarketplaceOrderStatus { CREATED, SUBMITTED, SELLER_ACCEPTED, SELLER_REJECTED, FULFILLMENT_REQUESTED, CANCELLED, COMPLETED }
