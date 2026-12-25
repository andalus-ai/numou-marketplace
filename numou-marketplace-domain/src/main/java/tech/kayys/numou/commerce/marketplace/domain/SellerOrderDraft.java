package tech.kayys.numou.commerce.marketplace.domain;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Seller-scoped order intent produced from a multi-seller cart. */
public record SellerOrderDraft(
        UUID orderId,
        String sellerPartyId,
        List<MarketplaceCartLine> lines) {

    public SellerOrderDraft {
        Objects.requireNonNull(orderId, "orderId is required");
        if (sellerPartyId == null || sellerPartyId.isBlank())
            throw new IllegalArgumentException("sellerPartyId is required");
        sellerPartyId = sellerPartyId.trim();
        lines = List.copyOf(Objects.requireNonNull(lines, "lines are required"));
        if (lines.isEmpty()) throw new IllegalArgumentException("seller order must contain at least one line");
        final String normalizedSellerPartyId = sellerPartyId;
        if (lines.stream().anyMatch(line -> !normalizedSellerPartyId.equals(line.sellerPartyId())))
            throw new IllegalArgumentException("all order lines must belong to the same seller");
    }
}
