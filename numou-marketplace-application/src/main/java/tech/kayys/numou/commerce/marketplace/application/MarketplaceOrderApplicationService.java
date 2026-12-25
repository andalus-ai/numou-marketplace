package tech.kayys.numou.commerce.marketplace.application;

import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceOrderAuthorization;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceOrderRepository;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceOrder;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceOrderLine;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Tenant-scoped use cases. Multi-seller carts must be decomposed into one order per seller. */
public final class MarketplaceOrderApplicationService {
 private final MarketplaceOrderRepository orders; private final MarketplaceOrderAuthorization authorization; private final Clock clock;
 public MarketplaceOrderApplicationService(MarketplaceOrderRepository orders,MarketplaceOrderAuthorization authorization,Clock clock){this.orders=Objects.requireNonNull(orders);this.authorization=Objects.requireNonNull(authorization);this.clock=Objects.requireNonNull(clock);}
 public MarketplaceOrder create(String tenantId,String actorId,String buyerId,List<MarketplaceOrderLine> lines,String currency){Objects.requireNonNull(lines,"lines are required");if(lines.isEmpty())throw new IllegalArgumentException("Order must contain at least one line");String seller=lines.get(0).sellerId();if(lines.stream().anyMatch(line->!seller.equals(line.sellerId())))throw new IllegalArgumentException("A marketplace order must contain lines from exactly one seller");MarketplaceOrder order=MarketplaceOrder.create(UUID.randomUUID(),tenantId,buyerId,lines,currency,clock.instant());authorization.requireBuyer(tenantId,actorId,order);orders.create(order);return order;}
 public MarketplaceOrder submit(String tenantId,String actorId,UUID id){MarketplaceOrder current=load(tenantId,id);authorization.requireBuyer(tenantId,actorId,current);return transition(tenantId,current,current.submit(clock.instant()));}
 public MarketplaceOrder sellerAccept(String tenantId,String actorId,String sellerId,UUID id){MarketplaceOrder current=load(tenantId,id);requireOrderSeller(current,sellerId);authorization.requireSeller(tenantId,actorId,sellerId,current);return transition(tenantId,current,current.sellerAccept(clock.instant()));}
 public MarketplaceOrder sellerReject(String tenantId,String actorId,String sellerId,UUID id){MarketplaceOrder current=load(tenantId,id);requireOrderSeller(current,sellerId);authorization.requireSeller(tenantId,actorId,sellerId,current);return transition(tenantId,current,current.sellerReject(clock.instant()));}
 public MarketplaceOrder cancel(String tenantId,String actorId,UUID id,String reason){MarketplaceOrder current=load(tenantId,id);authorization.requireBuyer(tenantId,actorId,current);return transition(tenantId,current,current.cancel(reason,clock.instant()));}
 public MarketplaceOrder requestFulfillment(String tenantId,String actorId,UUID id){MarketplaceOrder current=load(tenantId,id);authorization.requireFulfillmentOperator(tenantId,actorId,current);return transition(tenantId,current,current.requestFulfillment(clock.instant()));}
 public MarketplaceOrder complete(String tenantId,String actorId,UUID id){MarketplaceOrder current=load(tenantId,id);authorization.requireFulfillmentOperator(tenantId,actorId,current);return transition(tenantId,current,current.complete(clock.instant()));}
 private static void requireOrderSeller(MarketplaceOrder order,String sellerId){if(sellerId==null||sellerId.isBlank()||order.lines().stream().anyMatch(line->!sellerId.equals(line.sellerId())))throw new SecurityException("Seller is not responsible for every line in this order");}
 private MarketplaceOrder load(String tenantId,UUID id){if(tenantId==null||tenantId.isBlank())throw new IllegalArgumentException("tenantId is required");Objects.requireNonNull(id,"orderId is required");return orders.findByTenantAndId(tenantId,id).orElseThrow(()->new IllegalArgumentException("Marketplace order not found"));}
 private MarketplaceOrder transition(String tenantId,MarketplaceOrder current,MarketplaceOrder next){if(!orders.replaceIfCurrentStatus(tenantId,current.id(),current.status(),next))throw new MarketplaceOrderConcurrentModificationException("Marketplace order changed concurrently; reload before retrying");return next;}
}
