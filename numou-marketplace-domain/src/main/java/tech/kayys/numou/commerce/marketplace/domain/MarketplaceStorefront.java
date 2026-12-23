package tech.kayys.numou.commerce.marketplace.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Public seller presence and merchandising settings; identity and KYC remain Party-owned. */
public record MarketplaceStorefront(UUID id, String tenantId, String sellerPartyId,
        String slug, String displayName, String description, String logoDocumentId,
        MarketplaceStorefrontStatus status, Instant createdAt, Instant updatedAt) {
    public MarketplaceStorefront {
        Objects.requireNonNull(id, "id is required");
        tenantId = required(tenantId, "tenantId");
        sellerPartyId = required(sellerPartyId, "sellerPartyId");
        slug = normalizeSlug(slug);
        displayName = required(displayName, "displayName");
        description = Objects.requireNonNullElse(description, "").trim();
        logoDocumentId = optional(logoDocumentId);
        Objects.requireNonNull(status, "status is required");
        Objects.requireNonNull(createdAt, "createdAt is required");
        Objects.requireNonNull(updatedAt, "updatedAt is required");
        if (updatedAt.isBefore(createdAt)) throw new IllegalArgumentException("updatedAt cannot precede createdAt");
    }
    public MarketplaceStorefront activate(Instant now) { return transition(MarketplaceStorefrontStatus.ACTIVE, now, MarketplaceStorefrontStatus.DRAFT, MarketplaceStorefrontStatus.SUSPENDED); }
    public MarketplaceStorefront suspend(Instant now) { return transition(MarketplaceStorefrontStatus.SUSPENDED, now, MarketplaceStorefrontStatus.ACTIVE); }
    public MarketplaceStorefront archive(Instant now) { return transition(MarketplaceStorefrontStatus.ARCHIVED, now, MarketplaceStorefrontStatus.DRAFT, MarketplaceStorefrontStatus.ACTIVE, MarketplaceStorefrontStatus.SUSPENDED); }
    private MarketplaceStorefront transition(MarketplaceStorefrontStatus next, Instant now, MarketplaceStorefrontStatus... allowed) {
        Objects.requireNonNull(now, "now is required");
        if (now.isBefore(updatedAt)) throw new IllegalArgumentException("Transition time cannot precede updatedAt");
        for (MarketplaceStorefrontStatus state : allowed) if (status == state)
            return new MarketplaceStorefront(id, tenantId, sellerPartyId, slug, displayName, description, logoDocumentId, next, createdAt, now);
        throw new IllegalStateException("Storefront cannot transition from " + status + " to " + next);
    }
    private static String normalizeSlug(String value) {
        String slug = required(value, "slug").toLowerCase(java.util.Locale.ROOT);
        if (!slug.matches("[a-z0-9]+(?:-[a-z0-9]+)*")) throw new IllegalArgumentException("slug must contain lowercase letters, digits, and single hyphens");
        return slug;
    }
    private static String required(String value, String name) { if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required"); return value.trim(); }
    private static String optional(String value) { return value == null || value.isBlank() ? null : value.trim(); }
}
