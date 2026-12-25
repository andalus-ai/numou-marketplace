package tech.kayys.numou.commerce.marketplace.application;

import tech.kayys.numou.commerce.marketplace.application.port.CheckoutAttemptRepository;
import tech.kayys.numou.commerce.marketplace.application.port.CheckoutExecutionPort;
import tech.kayys.numou.commerce.marketplace.application.port.CheckoutExecutionResult;
import tech.kayys.numou.commerce.marketplace.application.port.CheckoutSnapshotCodec;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceActorContext;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceTenantContext;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutAttempt;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutAttemptStatus;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutPlan;

import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Durable application boundary for checkout execution.
 *
 * <p>The plan is snapshotted before any downstream side effect. Replays always decode that
 * stored snapshot, never rebuild a plan from a cart that may have changed. Downstream adapters
 * must still deduplicate by tenant + checkout attempt/idempotency key because a process can
 * fail after an external order/reservation succeeds but before this attempt records progress.</p>
 */
public final class MarketplaceCheckoutAttemptApplicationService {
    private final CheckoutAttemptRepository attempts;
    private final MarketplaceTenantContext tenantContext;
    private final MarketplaceActorContext actorContext;
    private final CheckoutExecutionPort execution;
    private final CheckoutSnapshotCodec codec;
    private final Clock clock;

    public MarketplaceCheckoutAttemptApplicationService(CheckoutAttemptRepository attempts,
            MarketplaceTenantContext tenantContext, MarketplaceActorContext actorContext,
            CheckoutExecutionPort execution, CheckoutSnapshotCodec codec, Clock clock) {
        this.attempts = Objects.requireNonNull(attempts);
        this.tenantContext = Objects.requireNonNull(tenantContext);
        this.actorContext = Objects.requireNonNull(actorContext);
        this.execution = Objects.requireNonNull(execution);
        this.codec = Objects.requireNonNull(codec);
        this.clock = Objects.requireNonNull(clock);
    }

    public CheckoutExecutionResult checkout(CheckoutPlan requestedPlan, String idempotencyKey) {
        Objects.requireNonNull(requestedPlan, "requestedPlan");
        String tenantId = required(tenantContext.requiredTenantId(), "trusted tenant context");
        String buyerId = required(actorContext.requiredActorPartyId(), "trusted actor context");
        if (!tenantId.equals(requestedPlan.tenantId()) || !buyerId.equals(requestedPlan.buyerPartyId()))
            throw new SecurityException("checkout plan does not match trusted tenant and buyer context");
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 200)
            throw new IllegalArgumentException("idempotencyKey must contain 1 to 200 characters");

        String snapshot = requiredJson(codec.encodePlan(requestedPlan), "encoded checkout plan");
        Instant now = clock.instant();
        CheckoutAttempt proposed = new CheckoutAttempt(UUID.randomUUID(), tenantId, buyerId,
                requestedPlan.cartId(), idempotencyKey, snapshot, CheckoutAttemptStatus.STARTED,
                0, null, null, null, now, now);
        CheckoutAttempt attempt = attempts.createOrLoad(proposed);

        if (!attempt.checkoutPlanJson().equals(snapshot))
            throw new MarketplaceCheckoutIdempotencyConflictException(
                    "checkout idempotency key is already bound to a different checkout plan");
        if (attempt.status() == CheckoutAttemptStatus.COMPLETED)
            return codec.decodeResult(attempt.resultJson());

        if (attempt.status() == CheckoutAttemptStatus.FAILED) {
            CheckoutAttempt retried = attempt.retry(laterThan(attempt.updatedAt()));
            attempt = attempts.save(retried, attempt.version());
        }

        // Always replay the immutable persisted snapshot, including after process interruption.
        CheckoutPlan persistedPlan = Objects.requireNonNull(
                codec.decodePlan(attempt.checkoutPlanJson()), "decoded checkout plan");
        CheckoutExecutionResult result;
        try {
            result = execution.execute(tenantId, buyerId, persistedPlan);
            validateResult(persistedPlan, result);

            if (attempt.status() == CheckoutAttemptStatus.STARTED) {
                CheckoutAttempt ordersCreated = attempt.ordersCreated(laterThan(attempt.updatedAt()));
                attempt = attempts.save(ordersCreated, attempt.version());
            }
            String resultJson = requiredJson(codec.encodeResult(result), "encoded checkout result");
            CheckoutAttempt completed = attempt.complete(resultJson, laterThan(attempt.updatedAt()));
            attempts.save(completed, attempt.version());
            return result;
        } catch (RuntimeException failure) {
            if (attempt.status() == CheckoutAttemptStatus.STARTED
                    || attempt.status() == CheckoutAttemptStatus.ORDERS_CREATED) {
                try {
                    CheckoutAttempt failed = attempt.fail("CHECKOUT_EXECUTION_FAILED",
                            safeMessage(failure), laterThan(attempt.updatedAt()));
                    attempts.save(failed, attempt.version());
                } catch (RuntimeException persistenceFailure) {
                    failure.addSuppressed(persistenceFailure);
                }
            }
            throw failure;
        }
    }

    private Instant laterThan(Instant previous) {
        Instant now = clock.instant();
        return now.isAfter(previous) ? now : previous.plusNanos(1);
    }

    private static void validateResult(CheckoutPlan plan, CheckoutExecutionResult result) {
        Objects.requireNonNull(result, "checkout execution result");
        Set<String> expected = new HashSet<>();
        plan.sellerOrders().forEach(order ->
                expected.add(order.sellerPartyId() + ":" + order.orderId()));
        Set<String> actual = new HashSet<>();
        result.sellerOrders().forEach(order ->
                actual.add(order.sellerPartyId() + ":" + order.orderId()));
        if (actual.size() != result.sellerOrders().size() || !actual.equals(expected))
            throw new IllegalStateException("checkout execution returned missing, duplicate, or unexpected seller orders");
    }

    private static String required(String value, String source) {
        if (value == null || value.isBlank()) throw new SecurityException(source + " is missing");
        return value.trim();
    }

    private static String requiredJson(String value, String source) {
        if (value == null || value.isBlank() || !value.stripLeading().startsWith("{"))
            throw new IllegalArgumentException(source + " must be a JSON object");
        return value;
    }

    private static String safeMessage(RuntimeException failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) return failure.getClass().getSimpleName();
        return message.length() > 1900 ? message.substring(0, 1900) : message;
    }
}
