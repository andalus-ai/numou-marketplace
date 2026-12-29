package tech.kayys.numou.commerce.marketplace.infrastructure.outbox;

import javax.sql.DataSource;
import java.sql.*;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/** PostgreSQL outbox store. Claiming is short-lived; external publication happens after claim commits. */
public final class JdbcMarketplaceOutboxStore {
    public record ClaimedEvent(UUID eventId, String tenantId, String aggregateType,
            String aggregateId, String eventType, String payloadJson, Instant occurredAt,
            UUID leaseToken, int attempts) {}

    private final DataSource dataSource;

    public JdbcMarketplaceOutboxStore(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource);
    }

    public void append(Connection connection, MarketplaceOutboxEvent event) throws SQLException {
        MarketplaceEventContract.validateEnvelope(event);
        String sql = """
            INSERT INTO marketplace_outbox
              (event_id, tenant_id, aggregate_type, aggregate_id, event_type, payload, occurred_at)
            VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb), ?)
            """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, event.eventId());
            statement.setString(2, event.tenantId());
            statement.setString(3, event.aggregateType());
            statement.setString(4, event.aggregateId());
            statement.setString(5, event.eventType());
            statement.setString(6, event.payloadJson());
            statement.setTimestamp(7, Timestamp.from(event.occurredAt()));
            statement.executeUpdate();
        }
    }

    /** Atomically leases ready rows. Expired leases are eligible for recovery. */
    public List<ClaimedEvent> claim(int limit, Instant now, Duration leaseDuration) {
        if (limit < 1 || limit > 500) throw new IllegalArgumentException("limit must be 1..500");
        Objects.requireNonNull(now); Objects.requireNonNull(leaseDuration);
        if (leaseDuration.isNegative() || leaseDuration.isZero()) throw new IllegalArgumentException("leaseDuration must be positive");
        UUID token = UUID.randomUUID();
        String sql = """
            WITH candidates AS (
              SELECT event_id FROM marketplace_outbox
              WHERE published_at IS NULL AND next_attempt_at <= ?
                AND (lease_until IS NULL OR lease_until <= ?)
              ORDER BY occurred_at, event_id
              FOR UPDATE SKIP LOCKED
              LIMIT ?
            )
            UPDATE marketplace_outbox o
            SET lease_token = ?, lease_until = ?
            FROM candidates c
            WHERE o.event_id = c.event_id
            RETURNING o.event_id, o.tenant_id, o.aggregate_type, o.aggregate_id,
                      o.event_type, o.payload::text, o.occurred_at, o.attempts
            """;
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement s = c.prepareStatement(sql)) {
                s.setTimestamp(1, Timestamp.from(now)); s.setTimestamp(2, Timestamp.from(now));
                s.setInt(3, limit); s.setObject(4, token);
                s.setTimestamp(5, Timestamp.from(now.plus(leaseDuration)));
                List<ClaimedEvent> result = new ArrayList<>();
                try (ResultSet r = s.executeQuery()) {
                    while (r.next()) result.add(new ClaimedEvent(r.getObject(1, UUID.class),
                            r.getString(2), r.getString(3), r.getString(4), r.getString(5),
                            r.getString(6), r.getTimestamp(7).toInstant(), token, r.getInt(8)));
                }
                c.commit();
                return List.copyOf(result);
            } catch (SQLException e) { c.rollback(); throw e; }
        } catch (SQLException e) { throw new IllegalStateException("Could not claim marketplace outbox events", e); }
    }

    public boolean markPublished(UUID eventId, UUID leaseToken, Instant publishedAt) {
        return update("UPDATE marketplace_outbox SET published_at=?, lease_token=NULL, lease_until=NULL, last_error=NULL WHERE event_id=? AND lease_token=? AND published_at IS NULL",
                s -> { s.setTimestamp(1, Timestamp.from(publishedAt)); s.setObject(2, eventId); s.setObject(3, leaseToken); });
    }

    public boolean markFailed(UUID eventId, UUID leaseToken, Instant nextAttemptAt, String error) {
        String safeError = error == null ? "Unknown publication failure" : error.substring(0, Math.min(error.length(), 2000));
        return update("UPDATE marketplace_outbox SET attempts=attempts+1, next_attempt_at=?, last_error=?, lease_token=NULL, lease_until=NULL WHERE event_id=? AND lease_token=? AND published_at IS NULL",
                s -> { s.setTimestamp(1, Timestamp.from(nextAttemptAt)); s.setString(2, safeError); s.setObject(3, eventId); s.setObject(4, leaseToken); });
    }

    private boolean update(String sql, Binder binder) {
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement(sql)) {
            binder.bind(s); return s.executeUpdate() == 1;
        } catch (SQLException e) { throw new IllegalStateException("Could not update marketplace outbox event", e); }
    }
    @FunctionalInterface private interface Binder { void bind(PreparedStatement statement) throws SQLException; }
}
