package tech.kayys.numou.commerce.marketplace.infrastructure.persistence;

import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceOrderRepository;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceOrder;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceOrderLine;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceOrderStatus;

import javax.sql.DataSource;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Tenant-scoped PostgreSQL order adapter. Header and immutable lines commit atomically. */
public final class JdbcMarketplaceOrderRepository implements MarketplaceOrderRepository {
    private final DataSource dataSource;

    public JdbcMarketplaceOrderRepository(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource is required");
    }

    @Override
    public void create(MarketplaceOrder order) {
        Objects.requireNonNull(order, "order is required");
        String sellerId = order.lines().get(0).sellerId();
        String header = """
                INSERT INTO marketplace_order
                    (id, tenant_id, buyer_id, seller_id, currency, status,
                     cancellation_reason, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        String lineSql = """
                INSERT INTO marketplace_order_line
                    (tenant_id, order_id, line_index, line_id, product_id, offering_id,
                     seller_id, description, quantity, unit, unit_price, currency)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement s = c.prepareStatement(header)) {
                    s.setObject(1, order.id());
                    s.setString(2, order.tenantId());
                    s.setString(3, order.buyerId());
                    s.setString(4, sellerId);
                    s.setString(5, order.currency());
                    s.setString(6, order.status().name());
                    s.setString(7, order.cancellationReason());
                    s.setTimestamp(8, Timestamp.from(order.createdAt()));
                    s.setTimestamp(9, Timestamp.from(order.updatedAt()));
                    s.executeUpdate();
                }
                try (PreparedStatement s = c.prepareStatement(lineSql)) {
                    for (int i = 0; i < order.lines().size(); i++) {
                        MarketplaceOrderLine line = order.lines().get(i);
                        s.setString(1, order.tenantId());
                        s.setObject(2, order.id());
                        s.setInt(3, i);
                        s.setString(4, line.lineId());
                        s.setString(5, line.productId());
                        s.setString(6, line.offeringId());
                        s.setString(7, line.sellerId());
                        s.setString(8, line.description());
                        s.setBigDecimal(9, line.quantity());
                        s.setString(10, line.unit());
                        s.setBigDecimal(11, line.unitPrice());
                        s.setString(12, line.currency());
                        s.addBatch();
                    }
                    s.executeBatch();
                }
                c.commit();
            } catch (SQLException | RuntimeException e) {
                rollback(c, e);
                throw e;
            }
        } catch (SQLException e) {
            throw new MarketplacePersistenceException("Failed to create marketplace order", e);
        }
    }

    @Override
    public Optional<MarketplaceOrder> findByTenantAndId(String tenantId, UUID orderId) {
        requireTenant(tenantId);
        Objects.requireNonNull(orderId, "orderId is required");
        try (Connection c = dataSource.getConnection()) {
            return load(c, tenantId, orderId);
        } catch (SQLException e) {
            throw new MarketplacePersistenceException("Failed to load marketplace order", e);
        }
    }

    @Override
    public boolean replaceIfCurrentStatus(String tenantId, UUID orderId,
                                          MarketplaceOrderStatus expectedStatus,
                                          MarketplaceOrder replacement) {
        requireTenant(tenantId);
        Objects.requireNonNull(orderId, "orderId is required");
        Objects.requireNonNull(expectedStatus, "expectedStatus is required");
        Objects.requireNonNull(replacement, "replacement is required");
        if (!tenantId.equals(replacement.tenantId()) || !orderId.equals(replacement.id())) {
            throw new IllegalArgumentException("Replacement order identity must match the tenant-scoped target");
        }
        String sql = """
                UPDATE marketplace_order
                   SET status = ?, cancellation_reason = ?, updated_at = ?
                 WHERE tenant_id = ? AND id = ? AND status = ?
                """;
        try (Connection c = dataSource.getConnection();
             PreparedStatement s = c.prepareStatement(sql)) {
            s.setString(1, replacement.status().name());
            s.setString(2, replacement.cancellationReason());
            s.setTimestamp(3, Timestamp.from(replacement.updatedAt()));
            s.setString(4, tenantId);
            s.setObject(5, orderId);
            s.setString(6, expectedStatus.name());
            return s.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new MarketplacePersistenceException("Failed to transition marketplace order", e);
        }
    }

    private Optional<MarketplaceOrder> load(Connection c, String tenantId, UUID orderId) throws SQLException {
        String sql = """
                SELECT id, tenant_id, buyer_id, currency, status, cancellation_reason, created_at, updated_at
                  FROM marketplace_order WHERE tenant_id = ? AND id = ?
                """;
        try (PreparedStatement s = c.prepareStatement(sql)) {
            s.setString(1, tenantId);
            s.setObject(2, orderId);
            try (ResultSet r = s.executeQuery()) {
                if (!r.next()) return Optional.empty();
                List<MarketplaceOrderLine> lines = loadLines(c, tenantId, orderId);
                return Optional.of(MarketplaceOrder.reconstitute(
                        r.getObject("id", UUID.class), r.getString("tenant_id"), r.getString("buyer_id"),
                        lines, r.getString("currency"), r.getTimestamp("created_at").toInstant(),
                        r.getTimestamp("updated_at").toInstant(),
                        MarketplaceOrderStatus.valueOf(r.getString("status")), r.getString("cancellation_reason")));
            }
        }
    }

    private List<MarketplaceOrderLine> loadLines(Connection c, String tenantId, UUID orderId) throws SQLException {
        String sql = """
                SELECT line_id, product_id, offering_id, seller_id, description, quantity,
                       unit, unit_price, currency
                  FROM marketplace_order_line
                 WHERE tenant_id = ? AND order_id = ?
                 ORDER BY line_index
                """;
        List<MarketplaceOrderLine> lines = new ArrayList<>();
        try (PreparedStatement s = c.prepareStatement(sql)) {
            s.setString(1, tenantId);
            s.setObject(2, orderId);
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) lines.add(new MarketplaceOrderLine(
                        r.getString("line_id"), r.getString("product_id"), r.getString("offering_id"),
                        r.getString("seller_id"), r.getString("description"), r.getBigDecimal("quantity"),
                        r.getString("unit"), r.getBigDecimal("unit_price"), r.getString("currency")));
            }
        }
        return List.copyOf(lines);
    }

    private static void requireTenant(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) throw new IllegalArgumentException("tenantId is required");
    }

    private static void rollback(Connection c, Throwable original) {
        try { c.rollback(); } catch (SQLException rollbackFailure) { original.addSuppressed(rollbackFailure); }
    }
}
