package tech.kayys.numou.commerce.marketplace.infrastructure.discovery;

import tech.kayys.numou.commerce.marketplace.infrastructure.outbox.JdbcMarketplaceInboxStore;
import tech.kayys.numou.commerce.marketplace.infrastructure.outbox.JdbcMarketplaceOutboxStore;
import tech.kayys.numou.commerce.marketplace.infrastructure.outbox.MarketplaceEventContract;
import tech.kayys.numou.commerce.marketplace.infrastructure.outbox.MarketplaceOutboxPublisher;
import javax.sql.DataSource;
import java.sql.*;
import java.util.*;

/**
 * Idempotent PostgreSQL projection consumer. Inbox receipt and projection changes
 * commit together; event payload is never trusted for searchable content.
 */
public final class JdbcMarketplaceDiscoveryProjectionConsumer implements MarketplaceOutboxPublisher {
    private static final String CONSUMER_NAME = "marketplace-discovery-projection-v1";
    private final DataSource dataSource;
    private final JdbcMarketplaceInboxStore inbox = new JdbcMarketplaceInboxStore();

    public JdbcMarketplaceDiscoveryProjectionConsumer(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource);
    }

    @Override
    public void publish(JdbcMarketplaceOutboxStore.ClaimedEvent event) throws SQLException {
        Objects.requireNonNull(event, "event");
        MarketplaceEventContract.requireSupportedVersion(event.eventType());
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                boolean firstDelivery = inbox.processOnce(connection, CONSUMER_NAME, event.eventId(),
                        event.tenantId(), event.eventType(), event.occurredAt());
                if (!firstDelivery) {
                    connection.commit();
                    return;
                }
                applyProjection(connection, event);
                connection.commit();
            } catch (Exception failure) {
                try { connection.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
                if (failure instanceof SQLException sql) throw sql;
                if (failure instanceof RuntimeException runtime) throw runtime;
                throw new SQLException("Marketplace discovery projection failed", failure);
            }
        }
    }

    private void applyProjection(Connection connection, JdbcMarketplaceOutboxStore.ClaimedEvent event)
            throws SQLException {
        switch (event.eventType()) {
            case "marketplace.listing.published.v1",
                 "marketplace.listing.paused.v1",
                 "marketplace.listing.archived.v1" ->
                    refreshListing(connection, event.tenantId(), UUID.fromString(event.aggregateId()));
            case "marketplace.storefront.activated.v1",
                 "marketplace.storefront.suspended.v1",
                 "marketplace.storefront.archived.v1" ->
                    refreshStorefront(connection, event.tenantId(), UUID.fromString(event.aggregateId()));
            default -> throw new IllegalArgumentException(
                    "Unsupported marketplace projection event: " + event.eventType());
        }
    }

    private void refreshStorefront(Connection c, String tenantId, UUID storefrontId) throws SQLException {
        String sql = "SELECT seller_party_id FROM marketplace_storefront WHERE tenant_id=? AND id=?";
        try (PreparedStatement s = c.prepareStatement(sql)) {
            s.setString(1, tenantId); s.setObject(2, storefrontId);
            String sellerPartyId;
            try (ResultSet r = s.executeQuery()) {
                if (!r.next()) return;
                sellerPartyId = r.getString(1);
            }
            refreshSeller(c, tenantId, sellerPartyId);
        }
    }

    private void refreshSeller(Connection c, String tenantId, String sellerPartyId) throws SQLException {
        String sql = "SELECT id FROM marketplace_listing WHERE tenant_id=? AND seller_party_id=?";
        try (PreparedStatement s = c.prepareStatement(sql)) {
            s.setString(1, tenantId); s.setString(2, sellerPartyId);
            List<UUID> ids = new ArrayList<>();
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) ids.add(r.getObject(1, UUID.class));
            }
            for (UUID id : ids) refreshListing(c, tenantId, id);
        }
    }

    private void refreshListing(Connection c, String tenantId, UUID listingId) throws SQLException {
        String upsert = """
            INSERT INTO marketplace_listing_search
              (tenant_id, listing_id, seller_party_id, title, summary, category_id, tags, storefront_slug, published_at)
            SELECT l.tenant_id, l.id, l.seller_party_id, l.title, l.description,
                   NULL, ARRAY[]::text[], sf.slug, l.updated_at
            FROM marketplace_listing l
            JOIN marketplace_storefront sf
              ON sf.tenant_id=l.tenant_id AND sf.seller_party_id=l.seller_party_id
            WHERE l.tenant_id=? AND l.id=? AND l.status='PUBLISHED' AND sf.status='ACTIVE'
            ON CONFLICT (tenant_id, listing_id) DO UPDATE SET
              seller_party_id=EXCLUDED.seller_party_id,
              title=EXCLUDED.title,
              summary=EXCLUDED.summary,
              storefront_slug=EXCLUDED.storefront_slug,
              published_at=EXCLUDED.published_at
            """;
        try (PreparedStatement s = c.prepareStatement(upsert)) {
            s.setString(1, tenantId); s.setObject(2, listingId);
            int rows = s.executeUpdate();
            if (rows == 0) {
                try (PreparedStatement delete = c.prepareStatement(
                        "DELETE FROM marketplace_listing_search WHERE tenant_id=? AND listing_id=?")) {
                    delete.setString(1, tenantId); delete.setObject(2, listingId); delete.executeUpdate();
                }
            }
        }
    }
}
