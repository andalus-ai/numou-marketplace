package tech.kayys.numou.commerce.marketplace.infrastructure.persistence;

import tech.kayys.numou.commerce.marketplace.application.port.CheckoutAttemptLeaseRepository;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutAttempt;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutAttemptStatus;
import tech.kayys.numou.commerce.marketplace.infrastructure.outbox.CheckoutAttemptOutboxEventFactory;
import tech.kayys.numou.commerce.marketplace.infrastructure.outbox.JdbcMarketplaceOutboxStore;

import javax.sql.DataSource;
import java.sql.*;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** PostgreSQL lease store. Claim uses SKIP LOCKED so competing recovery workers do not overlap. */
public final class JdbcCheckoutAttemptLeaseRepository implements CheckoutAttemptLeaseRepository {
    private final DataSource dataSource;
    private final JdbcMarketplaceOutboxStore outbox;

    public JdbcCheckoutAttemptLeaseRepository(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource);
        this.outbox = new JdbcMarketplaceOutboxStore(dataSource);
    }

    @Override
    public Optional<Claim> claimNext(String workerId, Instant now, Instant leaseUntil, int maxAttempts) {
        if (maxAttempts < 1) throw new IllegalArgumentException("maxAttempts must be positive");
        String owner = required(workerId);
        validateWindow(now, leaseUntil);
        UUID token = UUID.randomUUID();
        String sql = """
                WITH candidate AS (
                    SELECT id FROM marketplace_checkout_attempt
                    WHERE status IN ('STARTED', 'ORDERS_CREATED')
                      AND lease_attempt_count < ?
                      AND (lease_until IS NULL OR lease_until <= ?)
                    ORDER BY updated_at, created_at
                    FOR UPDATE SKIP LOCKED
                    LIMIT 1
                )
                UPDATE marketplace_checkout_attempt a
                SET lease_owner = ?, lease_token = ?, lease_until = ?,
                    lease_attempt_count = a.lease_attempt_count + 1
                FROM candidate c
                WHERE a.id = c.id
                RETURNING a.*
                """;
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement(sql)) {
            s.setInt(1, maxAttempts);
            s.setTimestamp(2, Timestamp.from(now));
            s.setString(3, owner);
            s.setObject(4, token);
            s.setTimestamp(5, Timestamp.from(leaseUntil));
            try (ResultSet r = s.executeQuery()) {
                if (!r.next()) return Optional.empty();
                return Optional.of(new Claim(map(r), owner, token, leaseUntil,
                        r.getInt("lease_attempt_count")));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("could not claim checkout recovery attempt", e);
        }
    }

    @Override
    public Optional<Claim> claimAttempt(String workerId, String tenantId, UUID attemptId,
            Instant now, Instant leaseUntil, int maxAttempts) {
        if (maxAttempts < 1) throw new IllegalArgumentException("maxAttempts must be positive");
        String owner = required(workerId);
        String tenant = required(tenantId);
        Objects.requireNonNull(attemptId, "attemptId");
        validateWindow(now, leaseUntil);
        UUID token = UUID.randomUUID();
        String sql = """
                UPDATE marketplace_checkout_attempt
                SET lease_owner = ?, lease_token = ?, lease_until = ?,
                    lease_attempt_count = lease_attempt_count + 1,
                    status = CASE WHEN status = 'FAILED' THEN 'STARTED' ELSE status END,
                    version = version + CASE WHEN status = 'FAILED' THEN 1 ELSE 0 END,
                    failure_code = NULL, failure_message = NULL,
                    updated_at = CASE WHEN status = 'FAILED' THEN ? ELSE updated_at END
                WHERE tenant_id = ? AND id = ?
                  AND status IN ('STARTED', 'ORDERS_CREATED', 'FAILED')
                  AND lease_attempt_count < ?
                  AND (lease_until IS NULL OR lease_until <= ?)
                RETURNING *
                """;
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                String previousStatus;
                Instant previousUpdatedAt;
                try (PreparedStatement lock = c.prepareStatement("""
                        SELECT status, updated_at FROM marketplace_checkout_attempt
                        WHERE tenant_id = ? AND id = ? FOR UPDATE
                        """)) {
                    lock.setString(1, tenant);
                    lock.setObject(2, attemptId);
                    try (ResultSet r = lock.executeQuery()) {
                        if (!r.next()) {
                            c.commit();
                            return Optional.empty();
                        }
                        previousStatus = r.getString("status");
                        previousUpdatedAt = r.getTimestamp("updated_at").toInstant();
                    }
                }
                Instant retryAt = laterThan(previousUpdatedAt, now);
                try (PreparedStatement s = c.prepareStatement(sql)) {
                    s.setString(1, owner);
                    s.setObject(2, token);
                    s.setTimestamp(3, Timestamp.from(leaseUntil));
                    s.setTimestamp(4, Timestamp.from(retryAt));
                    s.setString(5, tenant);
                    s.setObject(6, attemptId);
                    s.setInt(7, maxAttempts);
                    s.setTimestamp(8, Timestamp.from(now));
                    try (ResultSet r = s.executeQuery()) {
                        if (!r.next()) {
                            c.commit();
                            return Optional.empty();
                        }
                        CheckoutAttempt attempt = map(r);
                        Claim claim = new Claim(attempt, owner, token, leaseUntil,
                                r.getInt("lease_attempt_count"));
                        if (CheckoutAttemptStatus.FAILED.name().equals(previousStatus))
                            outbox.append(c, CheckoutAttemptOutboxEventFactory.retried(attempt));
                        c.commit();
                        return Optional.of(claim);
                    }
                }
            } catch (Exception failure) {
                try { c.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
                if (failure instanceof RuntimeException runtime) throw runtime;
                throw new IllegalStateException("could not claim checkout attempt", failure);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("could not claim checkout attempt", e);
        }
    }

    @Override
    public CheckoutAttempt saveUnderLease(CheckoutAttempt attempt, long expectedVersion, UUID leaseToken, Instant now) {
        Objects.requireNonNull(attempt, "attempt");
        Objects.requireNonNull(leaseToken, "leaseToken");
        Objects.requireNonNull(now, "now");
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
                WHERE tenant_id = ? AND id = ? AND version = ? AND lease_token = ? AND lease_until > ?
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
                s.setObject(10, leaseToken);
                s.setTimestamp(11, Timestamp.from(now));
                s.setString(12, attempt.buyerPartyId());
                s.setObject(13, attempt.cartId());
                s.setString(14, attempt.idempotencyKey());
                s.setString(15, attempt.checkoutPlanJson());
                if (s.executeUpdate() != 1)
                    throw new MarketplaceOptimisticLockException("checkout lease was lost or attempt version changed");
            }
                outbox.append(c, CheckoutAttemptOutboxEventFactory.changed(attempt));
                c.commit();
                return attempt;
            } catch (Exception failure) {
                try { c.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
                if (failure instanceof RuntimeException runtime) throw runtime;
                throw new IllegalStateException("could not update leased checkout attempt", failure);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("could not update leased checkout attempt", e);
        }
    }

    @Override
    public boolean renew(UUID attemptId, String tenantId, UUID leaseToken, Instant now, Instant leaseUntil) {
        Objects.requireNonNull(attemptId);
        Objects.requireNonNull(leaseToken);
        validateWindow(now, leaseUntil);
        String sql = """
                UPDATE marketplace_checkout_attempt
                SET lease_until = ?
                WHERE tenant_id = ? AND id = ? AND lease_token = ?
                  AND lease_until > ? AND status IN ('STARTED', 'ORDERS_CREATED')
                """;
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement(sql)) {
            s.setTimestamp(1, Timestamp.from(leaseUntil));
            s.setString(2, required(tenantId));
            s.setObject(3, attemptId);
            s.setObject(4, leaseToken);
            s.setTimestamp(5, Timestamp.from(now));
            return s.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("could not renew checkout lease", e);
        }
    }

    @Override
    public boolean release(UUID attemptId, String tenantId, UUID leaseToken) {
        String sql = """
                UPDATE marketplace_checkout_attempt
                SET lease_owner = NULL, lease_token = NULL, lease_until = NULL
                WHERE tenant_id = ? AND id = ? AND lease_token = ?
                """;
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement(sql)) {
            s.setString(1, required(tenantId));
            s.setObject(2, Objects.requireNonNull(attemptId));
            s.setObject(3, Objects.requireNonNull(leaseToken));
            return s.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("could not release checkout lease", e);
        }
    }

    private static CheckoutAttempt map(ResultSet r) throws SQLException {
        return new CheckoutAttempt(r.getObject("id", UUID.class), r.getString("tenant_id"),
                r.getString("buyer_party_id"), r.getObject("cart_id", UUID.class),
                r.getString("idempotency_key"), r.getString("checkout_plan"),
                CheckoutAttemptStatus.valueOf(r.getString("status")), r.getLong("version"),
                r.getString("result"), r.getString("failure_code"), r.getString("failure_message"),
                r.getTimestamp("created_at").toInstant(), r.getTimestamp("updated_at").toInstant());
    }

    private static Instant laterThan(Instant previous, Instant requested) {
        Instant candidate = (requested.isAfter(previous) ? requested : previous)
                .truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        return candidate.isAfter(previous) ? candidate : previous.plusNanos(1_000);
    }

    private static void validateWindow(Instant now, Instant until) {
        Objects.requireNonNull(now, "now");
        Objects.requireNonNull(until, "leaseUntil");
        if (!until.isAfter(now)) throw new IllegalArgumentException("leaseUntil must be after now");
    }

    private static String required(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("value is required");
        return value.trim();
    }
}
