package tech.kayys.numou.commerce.marketplace.domain;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Search read-model; price, stock, seller verification, and canonical offering remain external. */
public record MarketplaceListingCard(UUID listingId, String sellerPartyId, String title,
        String summary, String categoryId, List<String> tags, String storefrontSlug,
        Instant publishedAt) {
    public MarketplaceListingCard {
        Objects.requireNonNull(listingId, "listingId is required");
        sellerPartyId = required(sellerPartyId, "sellerPartyId");
        title = required(title, "title"); summary = Objects.requireNonNullElse(summary, "").trim();
        categoryId = categoryId == null || categoryId.isBlank() ? null : categoryId.trim();
        tags = tags == null ? List.of() : List.copyOf(tags);
        storefrontSlug = storefrontSlug == null || storefrontSlug.isBlank() ? null : storefrontSlug.trim();
        Objects.requireNonNull(publishedAt, "publishedAt is required");
    }
    private static String required(String value, String name) { if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required"); return value.trim(); }
}
