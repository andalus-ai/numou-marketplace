package tech.kayys.numou.commerce.marketplace.infrastructure.persistence;

import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceCartRepository;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceCart;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceCartLine;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceCartStatus;

import javax.sql.DataSource;
import java.sql.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Tenant/buyer-scoped PostgreSQL cart store with atomic line snapshots and timestamp CAS. */
public final class JdbcMarketplaceCartRepository implements MarketplaceCartRepository {
    private final DataSource dataSource;

    public JdbcMarketplaceCartRepository(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource is required");
    }

    @Override
    public Optional<MarketplaceCart> findByTenantBuyerAndId(String tenantId, String buyerPartyId, UUID cartId) {
        requireText(tenantId, "tenantId");
        requireText(buyerPartyId, "buyerPartyId");
        Objects.requireNonNull(cartId, "cartId is required");
        try (Connection c = dataSource.getConnection()) {
            String sql = """
                    SELECT id, tenant_id, buyer_id, status, created_at, updated_at
                      FROM marketplace_cart
                     WHERE tenant_id = ? AND buyer_id = ? AND id = ?
                    """;
            try (PreparedStatement s = c.prepareStatement(sql)) {
                s.setString(1, tenantId);
                s.setString(2, buyerPartyId);
                s.setObject(3, cartId);
                try (ResultSet r = s.executeQuery()) {
                    if (!r.next()) return Optional.empty();
                    List<MarketplaceCartLine> lines = loadLines(c, tenantId, buyerPartyId, cartId);
                    return Optional.of(new MarketplaceCart(
                            r.getObject("id", UUID.class), r.getString("tenant_id"), r.getString("buyer_id"),
                            lines, MarketplaceCartStatus.valueOf(r.getString("status")),
                            r.getTimestamp("created_at").toInstant(), r.getTimestamp("updated_at").toInstant()));
                }
            }
        } catch (SQLException e) {
            throw new MarketplacePersistenceException("Failed to load marketplace cart", e);
        }
    }

    @Override
    public MarketplaceCart save(MarketplaceCart cart, Instant expectedUpdatedAt) {
        Objects.requireNonNull(cart, "cart is required");
        if (expectedUpdatedAt != null && !cart.updatedAt().isAfter(expectedUpdatedAt))
            throw new IllegalArgumentException("updatedAt must advance beyond expectedUpdatedAt");
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                if (expectedUpdatedAt == null) {
                    insertHeader(c, cart);
                } else {
                    updateHeader(c, cart, expectedUpdatedAt);
                    try (PreparedStatement delete = c.prepareStatement("""
                            DELETE FROM marketplace_cart_line
                             WHERE tenant_id = ? AND buyer_id = ? AND cart_id = ?
                            """)) {
                        delete.setString(1, cart.tenantId());
                        delete.setString(2, cart.buyerPartyId());
                        delete.setObject(3, cart.id());
                        delete.executeUpdate();
                    }
                }
                insertLines(c, cart);
                c.commit();
                return cart;
            } catch (SQLException | RuntimeException failure) {
                rollback(c, failure);
                throw failure;
            }
        } catch (MarketplaceOptimisticLockException e) {
            throw e;
        } catch (SQLException e) {
            throw new MarketplacePersistenceException("Failed to save marketplace cart", e);
        }
    }

    private static void insertHeader(Connection c, MarketplaceCart cart) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("""
                INSERT INTO marketplace_cart (id, tenant_id, buyer_id, status, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """)) {
            s.setObject(1, cart.id());
            s.setString(2, cart.tenantId());
            s.setString(3, cart.buyerPartyId());
            s.setString(4, cart.status().name());
            s.setTimestamp(5, Timestamp.from(cart.createdAt()));
            s.setTimestamp(6, Timestamp.from(cart.updatedAt()));
            s.executeUpdate();
        }
    }

    private static void updateHeader(Connection c, MarketplaceCart cart, Instant expectedUpdatedAt)
            throws SQLException {
        String sql = """
                UPDATE marketplace_cart
                   SET status = ?, updated_at = ?
                 WHERE tenant_id = ? AND buyer_id = ? AND id = ?
                   AND created_at = ? AND updated_at = ?
                """;
        try (PreparedStatement s = c.prepareStatement(sql)) {
            s.setString(1, cart.status().name());
            s.setTimestamp(2, Timestamp.from(cart.updatedAt()));
            s.setString(3, cart.tenantId());
            s.setString(4, cart.buyerPartyId());
            s.setObject(5, cart.id());
            s.setTimestamp(6, Timestamp.from(cart.createdAt()));
            s.setTimestamp(7, Timestamp.from(expectedUpdatedAt));
            if (s.executeUpdate() != 1)
                throw new MarketplaceOptimisticLockException(
                        "Marketplace cart changed concurrently or trusted tenant/buyer scope mismatched");
        }
    }

    private static void insertLines(Connection c, MarketplaceCart cart) throws SQLException {
        String sql = """
                INSERT INTO marketplace_cart_line
                    (tenant_id, buyer_id, cart_id, line_index, listing_id, offering_id,
                     seller_party_id, price_quote_id, quantity, configuration_ref)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement s = c.prepareStatement(sql)) {
            for (int i = 0; i < cart.lines().size(); i++) {
                MarketplaceCartLine line = cart.lines().get(i);
                s.setString(1, cart.tenantId());
                s.setString(2, cart.buyerPartyId());
                s.setObject(3, cart.id());
                s.setInt(4, i);
                s.setObject(5, line.listingId());
                s.setString(6, line.offeringId());
                s.setString(7, line.sellerPartyId());
                s.setString(8, line.priceQuoteId());
                s.setInt(9, line.quantity());
                s.setString(10, line.configurationRef());
                s.addBatch();
            }
            s.executeBatch();
        }
    }

    private static List<MarketplaceCartLine> loadLines(Connection c, String tenantId,
            String buyerPartyId, UUID cartId) throws SQLException {
        String sql = """
                SELECT listing_id, offering_id, seller_party_id, price_quote_id, quantity, configuration_ref
                  FROM marketplace_cart_line
                 WHERE tenant_id = ? AND buyer_id = ? AND cart_id = ?
                 ORDER BY line_index
                """;
        List<MarketplaceCartLine> lines = new ArrayList<>();
        try (PreparedStatement s = c.prepareStatement(sql)) {
            s.setString(1, tenantId);
            s.setString(2, buyerPartyId);
            s.setObject(3, cartId);
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) lines.add(new MarketplaceCartLine(
                        r.getObject("listing_id", UUID.class), r.getString("offering_id"),
                        r.getString("seller_party_id"), r.getString("price_quote_id"),
                        r.getInt("quantity"), r.getString("configuration_ref")));
            }
        }
        return List.copyOf(lines);
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
    }

    private static void rollback(Connection c, Throwable original) {
        try { c.rollback(); } catch (SQLException rollbackFailure) { original.addSuppressed(rollbackFailure); }
    }
}
