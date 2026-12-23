package tech.kayys.numou.commerce.marketplace.application.port;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** References to orders created by the authoritative order/commerce capability. */
public record CheckoutExecutionResult(List<SellerOrderReference> sellerOrders) {
    public CheckoutExecutionResult {
        sellerOrders = List.copyOf(Objects.requireNonNull(sellerOrders, "sellerOrders are required"));
        if (sellerOrders.isEmpty()) throw new IllegalArgumentException("checkout must produce at least one seller order");
    }

    public record SellerOrderReference(UUID orderId, String sellerPartyId, String externalOrderReference) {
        public SellerOrderReference {
            Objects.requireNonNull(orderId, "orderId is required");
            if (sellerPartyId == null || sellerPartyId.isBlank())
                throw new IllegalArgumentException("sellerPartyId is required");
            sellerPartyId = sellerPartyId.trim();
            if (externalOrderReference == null || externalOrderReference.isBlank())
                throw new IllegalArgumentException("externalOrderReference is required");
            externalOrderReference = externalOrderReference.trim();
        }
    }
}
