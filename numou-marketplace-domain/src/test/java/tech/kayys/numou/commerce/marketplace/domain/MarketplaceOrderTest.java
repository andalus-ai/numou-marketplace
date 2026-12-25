package tech.kayys.numou.commerce.marketplace.domain;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class MarketplaceOrderTest {
 private static final Instant NOW=Instant.parse("2026-10-28T00:00:00Z");
 private MarketplaceOrder order(){return MarketplaceOrder.create(UUID.randomUUID(),"tenant-1","buyer-1",List.of(new MarketplaceOrderLine("line-1","product-1","offer-1","seller-1","Fresh tomatoes",new BigDecimal("2.5"),"kg",new BigDecimal("18000.00"),"IDR")),"IDR",NOW);}
 @Test void followsSellerScopedCommercialLifecycle(){MarketplaceOrder accepted=order().submit(NOW.plusSeconds(1)).sellerAccept(NOW.plusSeconds(2));assertEquals(MarketplaceOrderStatus.SELLER_ACCEPTED,accepted.status());assertEquals("tenant-1",accepted.tenantId());assertEquals(MarketplaceOrderStatus.FULFILLMENT_REQUESTED,accepted.requestFulfillment(NOW.plusSeconds(3)).status());}
 @Test void rejectsInvalidQuantityAndMixedCurrency(){assertThrows(IllegalArgumentException.class,()->new MarketplaceOrderLine("l","p","o","s","Produce",BigDecimal.ZERO,"kg",BigDecimal.ONE,"IDR"));MarketplaceOrderLine usd=new MarketplaceOrderLine("l2","p2","o2","s2","Produce",BigDecimal.ONE,"kg",BigDecimal.ONE,"USD");assertThrows(IllegalArgumentException.class,()->MarketplaceOrder.create(UUID.randomUUID(),"t","b",List.of(usd),"IDR",NOW));}
 @Test void rejectsMixedSellerLines(){MarketplaceOrderLine other=new MarketplaceOrderLine("l2","p2","o2","seller-2","Eggs",BigDecimal.ONE,"dozen",new BigDecimal("30000"),"IDR");assertThrows(IllegalArgumentException.class,()->MarketplaceOrder.create(UUID.randomUUID(),"t","b",List.of(order().lines().get(0),other),"IDR",NOW));}
 @Test void cancellationRequiresReasonAndCannotCancelAfterFulfillmentRequested(){assertThrows(IllegalArgumentException.class,()->order().cancel(" ",NOW.plusSeconds(1)));MarketplaceOrder fulfillment=order().submit(NOW.plusSeconds(1)).sellerAccept(NOW.plusSeconds(2)).requestFulfillment(NOW.plusSeconds(3));assertThrows(IllegalStateException.class,()->fulfillment.cancel("buyer request",NOW.plusSeconds(4)));}
 @Test void snapshotsAreImmutableAndTimeCannotMoveBackwards(){MarketplaceOrder o=order();assertThrows(UnsupportedOperationException.class,()->o.lines().clear());assertThrows(IllegalArgumentException.class,()->o.submit(NOW.minusSeconds(1)));}
}
