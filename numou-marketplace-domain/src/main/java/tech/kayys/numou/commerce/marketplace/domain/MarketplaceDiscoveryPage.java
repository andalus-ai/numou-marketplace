package tech.kayys.numou.commerce.marketplace.domain;

import java.util.List;

public record MarketplaceDiscoveryPage(List<MarketplaceListingCard> items, int page, int pageSize, long totalItems) {
    public MarketplaceDiscoveryPage {
        items = List.copyOf(items);
        if (page < 0 || pageSize < 1 || totalItems < 0) throw new IllegalArgumentException("Invalid page metadata");
        if (items.size() > pageSize) throw new IllegalArgumentException("Page contains more items than pageSize");
    }
    public boolean hasNext() { return ((long) page + 1) * pageSize < totalItems; }
}
