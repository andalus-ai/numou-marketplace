package tech.kayys.numou.commerce.marketplace.infrastructure.outbox;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Versioned integration event envelope. payloadJson must be a valid JSON object. */
public record MarketplaceOutboxEvent(
        UUID eventId,
        String tenantId,
        String aggregateType,
        String aggregateId,
        String eventType,
        String payloadJson,
        Instant occurredAt) {
    public MarketplaceOutboxEvent {
        Objects.requireNonNull(eventId, "eventId");
        tenantId = required(tenantId, "tenantId");
        aggregateType = required(aggregateType, "aggregateType");
        aggregateId = required(aggregateId, "aggregateId");
        eventType = required(eventType, "eventType");
        payloadJson = required(payloadJson, "payloadJson");
        Objects.requireNonNull(occurredAt, "occurredAt");
        if (!payloadJson.stripLeading().startsWith("{")) {
            throw new IllegalArgumentException("payloadJson must be a JSON object");
        }
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
        return value;
    }
}
