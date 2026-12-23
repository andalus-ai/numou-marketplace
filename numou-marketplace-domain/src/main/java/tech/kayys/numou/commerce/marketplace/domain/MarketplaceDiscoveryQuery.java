package tech.kayys.numou.commerce.marketplace.domain;

import java.util.Objects;

/** Caller-controlled filters only. Tenant/marketplace visibility is supplied by trusted context. */
public record MarketplaceDiscoveryQuery(String text, String categoryId, String sellerPartyId,
        MarketplaceDiscoverySort sort, int page, int pageSize) {
    public MarketplaceDiscoveryQuery {
        text = normalize(text); categoryId = normalize(categoryId); sellerPartyId = normalize(sellerPartyId);
        sort = Objects.requireNonNullElse(sort, MarketplaceDiscoverySort.RELEVANCE);
        if (page < 0) throw new IllegalArgumentException("page cannot be negative");
        if (pageSize < 1 || pageSize > 100) throw new IllegalArgumentException("pageSize must be between 1 and 100");
    }
    private static String normalize(String value) { return value == null || value.isBlank() ? null : value.trim(); }
}
