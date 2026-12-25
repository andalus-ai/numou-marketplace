package tech.kayys.numou.commerce.marketplace.application.port;

import tech.kayys.numou.commerce.marketplace.domain.MarketplaceOrder;

/** Authorization adapter must resolve actor membership and permissions from trusted identity context. */
public interface MarketplaceOrderAuthorization {
 void requireBuyer(String tenantId,String actorId,MarketplaceOrder order);
 void requireSeller(String tenantId,String actorId,String sellerId,MarketplaceOrder order);
 void requireFulfillmentOperator(String tenantId,String actorId,MarketplaceOrder order);
}
