package tech.kayys.numou.commerce.marketplace.infrastructure.persistence;

import tech.kayys.numou.commerce.marketplace.application.port.CheckoutAttemptRepository;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutAttempt;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutAttemptStatus;
import tech.kayys.numou.commerce.marketplace.infrastructure.outbox.CheckoutAttemptOutboxEventFactory;
import tech.kayys.numou.commerce.marketplace.infrastructure.outbox.JdbcMarketplaceOutboxStore;

import javax.sql.DataSource;
import java.sql.*;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** PostgreSQL implementation with tenant-scoped uniqueness and optimistic version checks. */
public final class JdbcCheckoutAttemptRepository implements CheckoutAttemptRepository {
    private final DataSource dataSource;
    private final JdbcMarketplaceOutboxStore outbox;

    public JdbcCheckoutAttemptRepository(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource);
        this.outbox = new JdbcMarketplaceOutboxStore(dataSource);
    }

    @Override
    public CheckoutAttempt createOrLoad(CheckoutAttempt attempt) {
        Objects.requireNonNull(attempt, "attempt");
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                int inserted;
                try (PreparedStatement insert = connection.prepareStatement("""
                        INSERT INTO marketplace_checkout_attempt
                        (id, tenant_id, buyer_party_id, cart_id, idempotency_key, checkout_plan,
                         status, version, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?)
                        ON CONFLICT DO NOTHING
                        """)) {
                    insert.setObject(1, attempt.id());
                    insert.setString(2, attempt.tenantId());
                    insert.setString(3, attempt.buyerPartyId());
                    insert.setObject(4, attempt.cartId());
                    insert.setString(5, attempt.idempotencyKey());
                    insert.setString(6, attempt.checkoutPlanJson());
                    insert.setString(7, attempt.status().name());
                    insert.setLong(8, attempt.version());
                    insert.setTimestamp(9, Timestamp.from(attempt.createdAt()));
                    insert.setTimestamp(10, Timestamp.from(attempt.updatedAt()));
                    inserted = insert.executeUpdate();
                }

                CheckoutAttempt byCart = selectByCart(connection, attempt.tenantId(), attempt.cartId());
                CheckoutAttempt byKey = selectByKey(connection, attempt.tenantId(),
                        attempt.buyerPartyId(), attempt.idempotencyKey());
                if (byCart != null && byKey != null && !byCart.id().equals(byKey.id()))
                    throw new IllegalStateException("cart and idempotency key already belong to different checkout attempts");
                CheckoutAttempt existing = byCart != null ? byCart : byKey;
                if (existing == null) throw new IllegalStateException("checkout attempt insert was not observable");
                if (!existing.buyerPartyId().equals(attempt.buyerPartyId())
                        || !existing.cartId().equals(attempt.cartId())
                        || !existing.idempotencyKey().equals(attempt.idempotencyKey()))
                    throw new IllegalStateException("checkout cart or idempotency key is already bound to another request");
                if (inserted == 1) outbox.append(connection, CheckoutAttemptOutboxEventFactory.started(existing));
                connection.commit();
                return existing;
            } catch (Exception failure) {
                try { connection.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
                if (failure instanceof RuntimeException runtime) throw runtime;
                throw new IllegalStateException("could not create checkout attempt", failure);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("could not access checkout attempt store", e);
        }
    }

    @Override
    public Optional<CheckoutAttempt> findByTenantAndIdempotencyKey(
            String tenantId, String buyerPartyId, String idempotencyKey) {
        String sql = """
                SELECT * FROM marketplace_checkout_attempt
                WHERE tenant_id = ? AND buyer_party_id = ? AND idempotency_key = ?
                """;
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement(sql)) {
            s.setString(1, required(tenantId));
            s.setString(2, required(buyerPartyId));
            s.setString(3, required(idempotencyKey));
            try (ResultSet r = s.executeQuery()) {
                return r.next() ? Optional.of(map(r)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("could not read checkout attempt", e);
        }
    }

    @Override
    public CheckoutAttempt save(CheckoutAttempt attempt, long expectedVersion) {
        Objects.requireNonNull(attempt, "attempt");
        if (attempt.version() != expectedVersion + 1)
            throw new IllegalArgumentException("attempt version must advance exactly once");
        String allowedPreviousStates = switch (attempt.status()) {
            case ORDERS_CREATED -> "'STARTED'";
            case COMPLETED, FAILED -> "'STARTED', 'ORDERS_CREATED'";
            case STARTED -> "'FAILED'";
        };
        String sql = """
                UPDATE marketplace_checkout_attempt
                SET status = ?, version = ?, result = ?::jsonb, failure_code = ?, failure_message = ?,
                    updated_at = ?
                WHERE tenant_id = ? AND id = ? AND version = ?
                  AND buyer_party_id = ? AND cart_id = ? AND idempotency_key = ?
                  AND checkout_plan = ?::jsonb
                  AND status IN (%s)
                """.formatted(allowedPreviousStates);
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement s = c.prepareStatement(sql)) {
                s.setString(1, attempt.status().name());
                s.setLong(2, attempt.version());
                s.setString(3, attempt.resultJson());
                s.setString(4, attempt.failureCode());
                s.setString(5, attempt.failureMessage());
                s.setTimestamp(6, Timestamp.from(attempt.updatedAt()));
                s.setString(7, attempt.tenantId());
                s.setObject(8, attempt.id());
                s.setLong(9, expectedVersion);
                s.setString(10, attempt.buyerPartyId());
                s.setObject(11, attempt.cartId());
                s.setString(12, attempt.idempotencyKey());
                s.setString(13, attempt.checkoutPlanJson());
                if (s.executeUpdate() != 1)
                    throw new MarketplaceOptimisticLockException("checkout attempt changed or does not belong to tenant");
            }
                outbox.append(c, CheckoutAttemptOutboxEventFactory.changed(attempt));
                c.commit();
                return attempt;
            } catch (Exception failure) {
                try { c.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
                if (failure instanceof RuntimeException runtime) throw runtime;
                throw new IllegalStateException("could not update checkout attempt", failure);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("could not update checkout attempt", e);
        }
    }

    private static CheckoutAttempt selectByCart(Connection c, String tenantId, UUID cartId) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("""
                SELECT * FROM marketplace_checkout_attempt WHERE tenant_id = ? AND cart_id = ? FOR UPDATE
                """)) {
            s.setString(1, tenantId);
            s.setObject(2, cartId);
            try (ResultSet r = s.executeQuery()) { return r.next() ? map(r) : null; }
        }
    }

    private static CheckoutAttempt selectByKey(Connection c, String tenantId, String buyerId, String key)
            throws SQLException {
        try (PreparedStatement s = c.prepareStatement("""
                SELECT * FROM marketplace_checkout_attempt
                WHERE tenant_id = ? AND buyer_party_id = ? AND idempotency_key = ? FOR UPDATE
                """)) {
            s.setString(1, tenantId);
            s.setString(2, buyerId);
            s.setString(3, key);
            try (ResultSet r = s.executeQuery()) { return r.next() ? map(r) : null; }
        }
    }

    private static CheckoutAttempt map(ResultSet r) throws SQLException {
        return new CheckoutAttempt(
                r.getObject("id", UUID.class),
                r.getString("tenant_id"),
                r.getString("buyer_party_id"),
                r.getObject("cart_id", UUID.class),
                r.getString("idempotency_key"),
                r.getString("checkout_plan"),
                CheckoutAttemptStatus.valueOf(r.getString("status")),
                r.getLong("version"),
                r.getString("result"),
                r.getString("failure_code"),
                r.getString("failure_message"),
                r.getTimestamp("created_at").toInstant(),
                r.getTimestamp("updated_at").toInstant());
    }

    private static String required(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("value is required");
        return value.trim();
    }
}
