package tech.kayys.numou.commerce.marketplace.infrastructure.persistence;

import tech.kayys.numou.commerce.marketplace.application.port.CheckoutSellerProgressRepository;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutSellerProgress;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutSellerProgressStatus;
import tech.kayys.numou.commerce.marketplace.infrastructure.outbox.CheckoutSellerProgressOutboxEventFactory;
import tech.kayys.numou.commerce.marketplace.infrastructure.outbox.JdbcMarketplaceOutboxStore;

import javax.sql.DataSource;
import java.sql.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** PostgreSQL seller-partition checkpoint store with checkout lease fencing. */
public final class JdbcCheckoutSellerProgressRepository implements CheckoutSellerProgressRepository {
    private final DataSource dataSource;
    private final JdbcMarketplaceOutboxStore outbox;

    public JdbcCheckoutSellerProgressRepository(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource);
        this.outbox = new JdbcMarketplaceOutboxStore(dataSource);
    }

    @Override
    public CheckoutSellerProgress createOrLoad(CheckoutSellerProgress progress) {
        Objects.requireNonNull(progress, "progress");
        String insertSql = """
                INSERT INTO marketplace_checkout_seller_progress
                (id, tenant_id, checkout_attempt_id, cart_id, seller_order_id, seller_party_id,
                 pricing_quote_id, inventory_reservation_id, status, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (tenant_id, checkout_attempt_id, seller_order_id) DO NOTHING
                """;
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                int inserted;
                try (PreparedStatement s = c.prepareStatement(insertSql)) {
                    bind(s, progress);
                    inserted = s.executeUpdate();
                }
                CheckoutSellerProgress stored = select(c, progress.tenantId(),
                        progress.checkoutAttemptId(), progress.sellerOrderId());
                if (stored == null) throw new IllegalStateException("seller progress insert was not observable");
                if (!sameBinding(stored, progress))
                    throw new IllegalStateException("seller progress key is already bound to a different checkout partition");
                if (inserted == 1) outbox.append(c, CheckoutSellerProgressOutboxEventFactory.quoted(stored));
                c.commit();
                return stored;
            } catch (Exception failure) {
                try { c.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
                if (failure instanceof RuntimeException runtime) throw runtime;
                throw new IllegalStateException("could not create seller checkout progress", failure);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("could not access seller checkout progress store", e);
        }
    }

    @Override
    public Optional<CheckoutSellerProgress> find(String tenantId, UUID checkoutAttemptId, UUID sellerOrderId) {
        try (Connection c = dataSource.getConnection()) {
            return Optional.ofNullable(select(c, required(tenantId), Objects.requireNonNull(checkoutAttemptId),
                    Objects.requireNonNull(sellerOrderId)));
        } catch (SQLException e) {
            throw new IllegalStateException("could not read seller checkout progress", e);
        }
    }

    @Override
    public List<CheckoutSellerProgress> findByAttempt(String tenantId, UUID checkoutAttemptId) {
        String sql = """
                SELECT * FROM marketplace_checkout_seller_progress
                WHERE tenant_id = ? AND checkout_attempt_id = ?
                ORDER BY seller_order_id
                """;
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement(sql)) {
            s.setString(1, required(tenantId));
            s.setObject(2, Objects.requireNonNull(checkoutAttemptId));
            try (ResultSet r = s.executeQuery()) {
                List<CheckoutSellerProgress> result = new ArrayList<>();
                while (r.next()) result.add(map(r));
                return List.copyOf(result);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("could not list seller checkout progress", e);
        }
    }

    @Override
    public CheckoutSellerProgress saveUnderLease(CheckoutSellerProgress progress, long expectedVersion,
                                                  UUID leaseToken, Instant now) {
        Objects.requireNonNull(progress, "progress");
        Objects.requireNonNull(leaseToken, "leaseToken");
        Objects.requireNonNull(now, "now");
        if (progress.version() != expectedVersion + 1)
            throw new IllegalArgumentException("seller progress version must advance exactly once");
        String previousStatus = switch (progress.status()) {
            case RESERVED -> "QUOTED";
            case ORDER_CREATED -> "RESERVED";
            case QUOTED -> throw new IllegalArgumentException("quoted checkpoint is created, not updated");
        };
        String sql = """
                UPDATE marketplace_checkout_seller_progress p
                SET inventory_reservation_id = ?, status = ?, version = ?, updated_at = ?
                WHERE p.tenant_id = ? AND p.checkout_attempt_id = ? AND p.seller_order_id = ?
                  AND p.id = ? AND p.version = ? AND p.status = ?
                  AND p.cart_id = ? AND p.seller_party_id = ? AND p.pricing_quote_id = ?
                  AND p.inventory_reservation_id IS NOT DISTINCT FROM ?
                  AND EXISTS (
                      SELECT 1 FROM marketplace_checkout_attempt a
                      WHERE a.tenant_id = p.tenant_id AND a.id = p.checkout_attempt_id
                        AND a.lease_token = ? AND a.lease_until > ?
                        AND a.status IN ('STARTED', 'ORDERS_CREATED')
                  )
                """;
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement s = c.prepareStatement(sql)) {
                    s.setString(1, progress.inventoryReservationId());
                    s.setString(2, progress.status().name());
                    s.setLong(3, progress.version());
                    s.setTimestamp(4, Timestamp.from(progress.updatedAt()));
                    s.setString(5, progress.tenantId());
                    s.setObject(6, progress.checkoutAttemptId());
                    s.setObject(7, progress.sellerOrderId());
                    s.setObject(8, progress.id());
                    s.setLong(9, expectedVersion);
                    s.setString(10, previousStatus);
                    s.setObject(11, progress.cartId());
                    s.setString(12, progress.sellerPartyId());
                    s.setString(13, progress.pricingQuoteId());
                    s.setString(14, previousStatus.equals("QUOTED") ? null : progress.inventoryReservationId());
                    s.setObject(15, leaseToken);
                    s.setTimestamp(16, Timestamp.from(now));
                    if (s.executeUpdate() != 1)
                        throw new MarketplaceOptimisticLockException(
                                "seller progress changed, tenant scope mismatched, or checkout lease was lost");
                }
                outbox.append(c, CheckoutSellerProgressOutboxEventFactory.changed(progress));
                c.commit();
                return progress;
            } catch (Exception failure) {
                try { c.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
                if (failure instanceof RuntimeException runtime) throw runtime;
                throw new IllegalStateException("could not update seller checkout progress", failure);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("could not update seller checkout progress", e);
        }
    }

    private static void bind(PreparedStatement s, CheckoutSellerProgress p) throws SQLException {
        s.setObject(1, p.id());
        s.setString(2, p.tenantId());
        s.setObject(3, p.checkoutAttemptId());
        s.setObject(4, p.cartId());
        s.setObject(5, p.sellerOrderId());
        s.setString(6, p.sellerPartyId());
        s.setString(7, p.pricingQuoteId());
        s.setString(8, p.inventoryReservationId());
        s.setString(9, p.status().name());
        s.setLong(10, p.version());
        s.setTimestamp(11, Timestamp.from(p.createdAt()));
        s.setTimestamp(12, Timestamp.from(p.updatedAt()));
    }

    private static CheckoutSellerProgress select(Connection c, String tenantId, UUID attemptId, UUID orderId)
            throws SQLException {
        try (PreparedStatement s = c.prepareStatement("""
                SELECT * FROM marketplace_checkout_seller_progress
                WHERE tenant_id = ? AND checkout_attempt_id = ? AND seller_order_id = ?
                """)) {
            s.setString(1, tenantId);
            s.setObject(2, attemptId);
            s.setObject(3, orderId);
            try (ResultSet r = s.executeQuery()) { return r.next() ? map(r) : null; }
        }
    }

    private static CheckoutSellerProgress map(ResultSet r) throws SQLException {
        return new CheckoutSellerProgress(r.getObject("id", UUID.class), r.getString("tenant_id"),
                r.getObject("checkout_attempt_id", UUID.class), r.getObject("cart_id", UUID.class),
                r.getObject("seller_order_id", UUID.class), r.getString("seller_party_id"),
                r.getString("pricing_quote_id"), r.getString("inventory_reservation_id"),
                CheckoutSellerProgressStatus.valueOf(r.getString("status")), r.getLong("version"),
                r.getTimestamp("created_at").toInstant(), r.getTimestamp("updated_at").toInstant());
    }

    private static boolean sameBinding(CheckoutSellerProgress a, CheckoutSellerProgress b) {
        return a.tenantId().equals(b.tenantId())
                && a.checkoutAttemptId().equals(b.checkoutAttemptId())
                && a.cartId().equals(b.cartId())
                && a.sellerOrderId().equals(b.sellerOrderId())
                && a.sellerPartyId().equals(b.sellerPartyId())
                && a.pricingQuoteId().equals(b.pricingQuoteId());
    }

    private static String required(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("value is required");
        return value.trim();
    }
}
