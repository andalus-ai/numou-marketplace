package tech.kayys.numou.commerce.marketplace.infrastructure.outbox;

import tech.kayys.numou.commerce.marketplace.domain.CheckoutAttempt;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Stable, versioned event envelope factory for durable checkout-attempt state transitions. */
public final class CheckoutAttemptOutboxEventFactory {
    private static final String AGGREGATE_TYPE = "marketplace-checkout-attempt";

    private CheckoutAttemptOutboxEventFactory() { }

    public static MarketplaceOutboxEvent started(CheckoutAttempt attempt) {
        return event(attempt, "marketplace.checkout-attempt.started.v1");
    }

    public static MarketplaceOutboxEvent retried(CheckoutAttempt attempt) {
        return event(attempt, "marketplace.checkout-attempt.retried.v1");
    }

    public static MarketplaceOutboxEvent changed(CheckoutAttempt attempt) {
        String type = switch (attempt.status()) {
            case STARTED -> "marketplace.checkout-attempt.started.v1";
            case ORDERS_CREATED -> "marketplace.checkout-attempt.orders-created.v1";
            case COMPLETED -> "marketplace.checkout-attempt.completed.v1";
            case FAILED -> "marketplace.checkout-attempt.failed.v1";
        };
        return event(attempt, type);
    }

    private static MarketplaceOutboxEvent event(CheckoutAttempt attempt, String type) {
        String payload = """
                {"schemaVersion":1,"checkoutAttemptId":"%s","cartId":"%s",
                 "buyerPartyId":"%s","status":"%s","version":%d,"failureCode":%s}
                """.formatted(attempt.id(), attempt.cartId(), json(attempt.buyerPartyId()),
                attempt.status().name(), attempt.version(),
                attempt.failureCode() == null ? "null" : "\"" + json(attempt.failureCode()) + "\"").trim();
        UUID eventId = UUID.nameUUIDFromBytes(
                (attempt.id() + ":" + attempt.version() + ":" + type).getBytes(StandardCharsets.UTF_8));
        return new MarketplaceOutboxEvent(eventId, attempt.tenantId(), AGGREGATE_TYPE,
                attempt.id().toString(), type, payload, attempt.updatedAt());
    }

    private static String json(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }
}
