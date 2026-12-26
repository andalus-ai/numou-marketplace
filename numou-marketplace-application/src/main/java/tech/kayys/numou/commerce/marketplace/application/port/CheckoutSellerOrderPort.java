package tech.kayys.numou.commerce.marketplace.application.port;

import tech.kayys.numou.commerce.marketplace.domain.MarketplaceOrderLine;
import java.util.List;
import java.util.UUID;

/**
 * Authoritative seller-order creation boundary. Implementations must enforce idempotency
 * within tenant scope: identical tenant + key + immutable command returns the original
 * seller order, while a changed command under the same key is rejected. Persist the key,
 * request fingerprint, seller order, reservation reference, pricing quote reference, and
 * priced line snapshot atomically (or provide an equivalent durable recovery boundary).
 */
public interface CheckoutSellerOrderPort {
    CheckoutExecutionResult.SellerOrderReference createOrGet(SellerOrderCommand command);

    record SellerOrderCommand(String tenantId, String buyerPartyId, UUID cartId,
                              UUID sellerOrderId, String sellerPartyId, String idempotencyKey,
                              String inventoryReservationId, String pricingQuoteId,
                              String currency, List<MarketplaceOrderLine> lines) {
        public SellerOrderCommand { lines = List.copyOf(lines); }
    }
}
