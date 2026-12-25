package tech.kayys.numou.commerce.marketplace.application.port;

import tech.kayys.numou.commerce.marketplace.domain.MarketplaceOrderLine;
import java.util.List;
import java.util.UUID;

/** Authoritative seller-order creation boundary; implementation must be idempotent. */
public interface CheckoutSellerOrderPort {
    CheckoutExecutionResult.SellerOrderReference createOrGet(SellerOrderCommand command);

    record SellerOrderCommand(String tenantId, String buyerPartyId, UUID cartId,
                              UUID sellerOrderId, String sellerPartyId, String idempotencyKey,
                              String inventoryReservationId, String pricingQuoteId,
                              String currency, List<MarketplaceOrderLine> lines) {
        public SellerOrderCommand { lines = List.copyOf(lines); }
    }
}
