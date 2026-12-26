package tech.kayys.numou.commerce.marketplace.application.port;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * References to authoritative seller orders plus optional Pricing/Inventory preparation references.
 * The preparation payload contains identifiers and validity metadata only; it never contains
 * authoritative monetary values or marketplace-owned inventory balances.
 */
public record CheckoutExecutionResult(
        List<SellerOrderReference> sellerOrders,
        CheckoutPreparationResult preparation) {

    public CheckoutExecutionResult {
        sellerOrders = List.copyOf(Objects.requireNonNull(sellerOrders, "sellerOrders are required"));
        if (sellerOrders.isEmpty()) throw new IllegalArgumentException("checkout must produce at least one seller order");
    }

    /** Backwards-compatible constructor for adapters that have not yet integrated preparation. */
    public CheckoutExecutionResult(List<SellerOrderReference> sellerOrders) {
        this(sellerOrders, null);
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
