package tech.kayys.numou.commerce.marketplace.infrastructure.outbox;

import tech.kayys.numou.commerce.marketplace.domain.MarketplaceListing;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceStorefront;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceLifecycleEventWriter;
import java.util.UUID;
import java.sql.*;
import java.time.Instant;
import java.util.Objects;

/**
 * Atomic lifecycle persistence boundary. Aggregate compare-and-swap and its integration
 * event are committed together; callers must not also save through standalone repositories.
 */
public final class JdbcMarketplaceLifecycleWriter implements MarketplaceLifecycleEventWriter {
    private final JdbcMarketplaceTransaction transactions;
    private final JdbcMarketplaceOutboxStore outbox;

    public JdbcMarketplaceLifecycleWriter(JdbcMarketplaceTransaction transactions,
            JdbcMarketplaceOutboxStore outbox) {
        this.transactions = Objects.requireNonNull(transactions);
        this.outbox = Objects.requireNonNull(outbox);
    }

    @Override
    public MarketplaceListing saveListing(MarketplaceListing listing, Instant expectedUpdatedAt, String eventType) {
        String payload = """
            {"schemaVersion":1,"listingId":"%s","sellerPartyId":"%s","status":"%s","title":"%s","description":"%s"}
            """.formatted(listing.id(), json(listing.sellerPartyId()), listing.status().name(),
                    json(listing.title()), json(listing.description())).trim();
        return saveListingAndAppend(listing, expectedUpdatedAt, new MarketplaceOutboxEvent(
                UUID.randomUUID(), listing.tenantId(), "marketplace-listing",
                listing.id().toString(), eventType, payload, listing.updatedAt()));
    }

    @Override
    public MarketplaceStorefront saveStorefront(MarketplaceStorefront storefront, Instant expectedUpdatedAt, String eventType) {
        String payload = """
            {"schemaVersion":1,"storefrontId":"%s","sellerPartyId":"%s","status":"%s","slug":"%s"}
            """.formatted(storefront.id(), json(storefront.sellerPartyId()),
                    storefront.status().name(), json(storefront.slug())).trim();
        return saveStorefrontAndAppend(storefront, expectedUpdatedAt, new MarketplaceOutboxEvent(
                UUID.randomUUID(), storefront.tenantId(), "marketplace-storefront",
                storefront.id().toString(), eventType, payload, storefront.updatedAt()));
    }

    private static String json(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }

    public MarketplaceListing saveListingAndAppend(MarketplaceListing listing,
            Instant expectedUpdatedAt, MarketplaceOutboxEvent event) {
        requireEvent(event, listing.tenantId(), "marketplace-listing", listing.id().toString());
        return transactions.execute(connection -> {
            String sql = """
                UPDATE marketplace_listing SET seller_party_id=?, offering_id=?, price_book_id=?,
                  title=?, description=?, status=?, updated_at=?
                WHERE tenant_id=? AND id=? AND updated_at=?
                """;
            try (PreparedStatement s = connection.prepareStatement(sql)) {
                s.setString(1, listing.sellerPartyId()); s.setString(2, listing.offeringId());
                s.setString(3, listing.priceBookId()); s.setString(4, listing.title());
                s.setString(5, listing.description()); s.setString(6, listing.status().name());
                s.setTimestamp(7, Timestamp.from(listing.updatedAt())); s.setString(8, listing.tenantId());
                s.setObject(9, listing.id()); s.setTimestamp(10, Timestamp.from(expectedUpdatedAt));
                if (s.executeUpdate() != 1) throw new IllegalStateException(
                        "Listing changed concurrently or does not exist: " + listing.id());
            }
            outbox.append(connection, event);
            return listing;
        });
    }

    public MarketplaceStorefront saveStorefrontAndAppend(MarketplaceStorefront storefront,
            Instant expectedUpdatedAt, MarketplaceOutboxEvent event) {
        requireEvent(event, storefront.tenantId(), "marketplace-storefront", storefront.id().toString());
        return transactions.execute(connection -> {
            String sql = """
                UPDATE marketplace_storefront SET slug=?, display_name=?, description=?,
                  logo_document_id=?, status=?, updated_at=?
                WHERE tenant_id=? AND id=? AND updated_at=?
                """;
            try (PreparedStatement s = connection.prepareStatement(sql)) {
                s.setString(1, storefront.slug()); s.setString(2, storefront.displayName());
                s.setString(3, storefront.description()); s.setString(4, storefront.logoDocumentId());
                s.setString(5, storefront.status().name()); s.setTimestamp(6, Timestamp.from(storefront.updatedAt()));
                s.setString(7, storefront.tenantId()); s.setObject(8, storefront.id());
                s.setTimestamp(9, Timestamp.from(expectedUpdatedAt));
                if (s.executeUpdate() != 1) throw new IllegalStateException(
                        "Storefront changed concurrently or does not exist: " + storefront.id());
            }
            outbox.append(connection, event);
            return storefront;
        });
    }

    private static void requireEvent(MarketplaceOutboxEvent event, String tenantId,
            String aggregateType, String aggregateId) {
        Objects.requireNonNull(event, "event");
        if (!tenantId.equals(event.tenantId()) || !aggregateType.equals(event.aggregateType())
                || !aggregateId.equals(event.aggregateId())) {
            throw new IllegalArgumentException("Outbox event must identify the same tenant and aggregate");
        }
    }
}
