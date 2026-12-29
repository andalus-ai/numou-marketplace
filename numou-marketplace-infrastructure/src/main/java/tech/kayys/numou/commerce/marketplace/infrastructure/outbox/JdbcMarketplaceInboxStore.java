package tech.kayys.numou.commerce.marketplace.infrastructure.outbox;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Subscriber receipt store. Call processOnce on the same connection/transaction
 * as the subscriber's projection or domain side effect.
 */
public final class JdbcMarketplaceInboxStore {
    public boolean processOnce(Connection connection, String consumerName, UUID eventId,
            String tenantId, String eventType, Instant occurredAt) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        require(consumerName, "consumerName");
        Objects.requireNonNull(eventId, "eventId");
        require(tenantId, "tenantId");
        require(eventType, "eventType");
        Objects.requireNonNull(occurredAt, "occurredAt");
        String sql = """
            INSERT INTO marketplace_inbox
              (consumer_name, event_id, tenant_id, event_type, occurred_at, processed_at)
            VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP)
            ON CONFLICT (consumer_name, event_id) DO NOTHING
            """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, consumerName);
            statement.setObject(2, eventId);
            statement.setString(3, tenantId);
            statement.setString(4, eventType);
            statement.setTimestamp(5, Timestamp.from(occurredAt));
            return statement.executeUpdate() == 1;
        }
    }

    private static String require(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
        return value;
    }
}
