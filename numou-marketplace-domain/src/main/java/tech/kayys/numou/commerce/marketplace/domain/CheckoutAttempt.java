package tech.kayys.numou.commerce.marketplace.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Durable lifecycle for one idempotent checkout request. */
public record CheckoutAttempt(
        UUID id,
        String tenantId,
        String buyerPartyId,
        UUID cartId,
        String idempotencyKey,
        String checkoutPlanJson,
        CheckoutAttemptStatus status,
        long version,
        String resultJson,
        String failureCode,
        String failureMessage,
        Instant createdAt,
        Instant updatedAt) {

    public CheckoutAttempt {
        Objects.requireNonNull(id, "id");
        tenantId = required(tenantId, "tenantId");
        buyerPartyId = required(buyerPartyId, "buyerPartyId");
        Objects.requireNonNull(cartId, "cartId");
        idempotencyKey = required(idempotencyKey, "idempotencyKey");
        checkoutPlanJson = required(checkoutPlanJson, "checkoutPlanJson");
        if (!checkoutPlanJson.stripLeading().startsWith("{"))
            throw new IllegalArgumentException("checkoutPlanJson must be a JSON object");
        Objects.requireNonNull(status, "status");
        if (version < 0) throw new IllegalArgumentException("version cannot be negative");
        if (status == CheckoutAttemptStatus.COMPLETED && (resultJson == null || resultJson.isBlank()))
            throw new IllegalArgumentException("completed attempt requires resultJson");
        if (status == CheckoutAttemptStatus.FAILED && (failureCode == null || failureCode.isBlank()))
            throw new IllegalArgumentException("failed attempt requires failureCode");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (updatedAt.isBefore(createdAt)) throw new IllegalArgumentException("updatedAt cannot precede createdAt");
    }

    public CheckoutAttempt ordersCreated(Instant at) {
        requireTransition(CheckoutAttemptStatus.ORDERS_CREATED, at);
        return copy(CheckoutAttemptStatus.ORDERS_CREATED, version + 1, null, null, null, at);
    }

    public CheckoutAttempt complete(String result, Instant at) {
        requireTransition(CheckoutAttemptStatus.COMPLETED, at);
        if (result == null || result.isBlank() || !result.stripLeading().startsWith("{"))
            throw new IllegalArgumentException("result must be a JSON object");
        return copy(CheckoutAttemptStatus.COMPLETED, version + 1, result, null, null, at);
    }

    public CheckoutAttempt fail(String code, String message, Instant at) {
        if (status == CheckoutAttemptStatus.COMPLETED || status == CheckoutAttemptStatus.FAILED)
            throw new IllegalStateException("terminal checkout attempt must be retried explicitly");
        if (at == null || at.isBefore(updatedAt)) throw new IllegalArgumentException("invalid transition time");
        return copy(CheckoutAttemptStatus.FAILED, version + 1, null,
                required(code, "failureCode"), message == null ? "" : message, at);
    }

    /** Retry retains the same attempt and idempotency key; downstream adapters must deduplicate by them. */
    public CheckoutAttempt retry(Instant at) {
        if (status != CheckoutAttemptStatus.FAILED)
            throw new IllegalStateException("only failed attempts can be retried");
        if (at == null || at.isBefore(updatedAt)) throw new IllegalArgumentException("invalid transition time");
        return copy(CheckoutAttemptStatus.STARTED, version + 1, null, null, null, at);
    }

    private void requireTransition(CheckoutAttemptStatus target, Instant at) {
        if (status == CheckoutAttemptStatus.COMPLETED || status == CheckoutAttemptStatus.FAILED)
            throw new IllegalStateException("terminal checkout attempt must be retried explicitly");
        if (target == CheckoutAttemptStatus.ORDERS_CREATED && status != CheckoutAttemptStatus.STARTED)
            throw new IllegalStateException("orders can only be marked created from STARTED");
        if (target == CheckoutAttemptStatus.COMPLETED && status != CheckoutAttemptStatus.STARTED
                && status != CheckoutAttemptStatus.ORDERS_CREATED)
            throw new IllegalStateException("checkout cannot be completed from " + status);
        if (at == null || at.isBefore(updatedAt)) throw new IllegalArgumentException("invalid transition time");
    }

    private CheckoutAttempt copy(CheckoutAttemptStatus next, long nextVersion, String result,
            String code, String message, Instant at) {
        return new CheckoutAttempt(id, tenantId, buyerPartyId, cartId, idempotencyKey, checkoutPlanJson,
                next, nextVersion, result, code, message, createdAt, at);
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
        return value.trim();
    }
}
