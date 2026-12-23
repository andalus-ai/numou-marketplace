package tech.kayys.numou.commerce.marketplace.domain;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Immutable decomposition of one cart into one order per seller. */
public record CheckoutPlan(UUID cartId, String tenantId, String buyerPartyId, List<SellerOrderDraft> sellerOrders) {
    public CheckoutPlan {
        Objects.requireNonNull(cartId, "cartId is required");
        tenantId = required(tenantId, "tenantId");
        buyerPartyId = required(buyerPartyId, "buyerPartyId");
        sellerOrders = List.copyOf(Objects.requireNonNull(sellerOrders, "sellerOrders are required"));
        if (sellerOrders.isEmpty()) throw new IllegalArgumentException("checkout plan must contain seller orders");
        long distinctSellers = sellerOrders.stream().map(SellerOrderDraft::sellerPartyId).distinct().count();
        if (distinctSellers != sellerOrders.size())
            throw new IllegalArgumentException("checkout plan must contain exactly one order per seller");
    }
    private static String required(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
        return value.trim();
    }
}
