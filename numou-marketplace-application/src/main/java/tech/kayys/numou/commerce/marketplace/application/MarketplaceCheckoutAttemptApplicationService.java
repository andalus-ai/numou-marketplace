package tech.kayys.numou.commerce.marketplace.application;

import tech.kayys.numou.commerce.marketplace.application.port.*;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutAttempt;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutAttemptStatus;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutPlan;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;

/** Synchronous checkout shares the durable lease boundary with background recovery workers. */
public final class MarketplaceCheckoutAttemptApplicationService implements MarketplaceCheckoutAttemptPort {
    private final CheckoutAttemptRepository attempts;
    private final CheckoutAttemptLeaseRepository leases;
    private final MarketplaceTenantContext tenantContext;
    private final MarketplaceActorContext actorContext;
    private final CheckoutExecutionPort execution;
    private final CheckoutSnapshotCodec codec;
    private final CheckoutLeaseHeartbeatRunner heartbeatRunner;
    private final Clock clock;
    private final String workerId;
    private final Duration leaseDuration;
    private final Duration heartbeatInterval;
    private final int maxLeaseAttempts;

    public MarketplaceCheckoutAttemptApplicationService(CheckoutAttemptRepository attempts,
            CheckoutAttemptLeaseRepository leases, MarketplaceTenantContext tenantContext,
            MarketplaceActorContext actorContext, CheckoutExecutionPort execution,
            CheckoutSnapshotCodec codec, CheckoutLeaseHeartbeatRunner heartbeatRunner,
            Clock clock, String workerId, Duration leaseDuration, Duration heartbeatInterval,
            int maxLeaseAttempts) {
        this.attempts = Objects.requireNonNull(attempts);
        this.leases = Objects.requireNonNull(leases);
        this.tenantContext = Objects.requireNonNull(tenantContext);
        this.actorContext = Objects.requireNonNull(actorContext);
        this.execution = Objects.requireNonNull(execution);
        this.codec = Objects.requireNonNull(codec);
        this.heartbeatRunner = Objects.requireNonNull(heartbeatRunner);
        this.clock = Objects.requireNonNull(clock);
        this.workerId = required(workerId, "workerId");
        this.leaseDuration = positive(leaseDuration, "leaseDuration");
        this.heartbeatInterval = positive(heartbeatInterval, "heartbeatInterval");
        if (heartbeatInterval.compareTo(leaseDuration) >= 0)
            throw new IllegalArgumentException("heartbeatInterval must be shorter than leaseDuration");
        if (maxLeaseAttempts < 1) throw new IllegalArgumentException("maxLeaseAttempts must be positive");
        this.maxLeaseAttempts = maxLeaseAttempts;
    }

    @Override
    public CheckoutExecutionResult checkout(CheckoutPlan requestedPlan, String idempotencyKey) {
        Objects.requireNonNull(requestedPlan, "requestedPlan");
        String tenantId = required(tenantContext.requiredTenantId(), "trusted tenant context");
        String buyerId = required(actorContext.requiredActorPartyId(), "trusted actor context");
        if (!tenantId.equals(requestedPlan.tenantId()) || !buyerId.equals(requestedPlan.buyerPartyId()))
            throw new SecurityException("checkout plan does not match trusted tenant and buyer context");
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 200)
            throw new IllegalArgumentException("idempotencyKey must contain 1 to 200 characters");

        CheckoutAttempt attempt = attempts.findByTenantAndIdempotencyKey(
                tenantId, buyerId, idempotencyKey).orElse(null);
        if (attempt == null) {
            String snapshot = requiredJson(codec.encodePlan(requestedPlan), "encoded checkout plan");
            Instant createdAt = clock.instant();
            CheckoutAttempt proposed = new CheckoutAttempt(java.util.UUID.randomUUID(), tenantId, buyerId,
                    requestedPlan.cartId(), idempotencyKey, snapshot, CheckoutAttemptStatus.STARTED,
                    0, null, null, null, createdAt, createdAt);
            // A concurrent request may win creation. Always continue from the stored winner's snapshot.
            attempt = attempts.createOrLoad(proposed);
        }

        if (!attempt.tenantId().equals(tenantId) || !attempt.buyerPartyId().equals(buyerId)
                || !attempt.cartId().equals(requestedPlan.cartId())
                || !attempt.idempotencyKey().equals(idempotencyKey))
            throw new MarketplaceCheckoutIdempotencyConflictException(
                    "checkout idempotency key is already bound to a different cart or actor");

        // The first accepted request owns the immutable plan. A retry must not rebuild execution
        // from a mutable cart or compare against a newly encoded plan.
        CheckoutPlan persistedPlan = Objects.requireNonNull(
                codec.decodePlan(attempt.checkoutPlanJson()), "decoded persisted checkout plan");
        if (!persistedPlan.cartId().equals(attempt.cartId())
                || !persistedPlan.tenantId().equals(tenantId)
                || !persistedPlan.buyerPartyId().equals(buyerId))
            throw new IllegalStateException("persisted checkout snapshot does not match its trusted attempt scope");

        if (attempt.status() == CheckoutAttemptStatus.COMPLETED)
            return codec.decodeResult(attempt.resultJson());

        Instant leaseNow = clock.instant();
        Optional<CheckoutAttemptLeaseRepository.Claim> claimResult = leases.claimAttempt(
                workerId, tenantId, attempt.id(), leaseNow, leaseNow.plus(leaseDuration), maxLeaseAttempts);
        if (claimResult.isEmpty())
            throw new MarketplaceCheckoutLeaseUnavailableException(
                    "checkout attempt is already leased or its retry limit has been reached");
        CheckoutAttemptLeaseRepository.Claim claim = claimResult.get();

        try {
            CheckoutPlan executionPlan = persistedPlan;
            Callable<CheckoutExecutionResult> operation = () -> {
                CheckoutExecutionResult result = execution.execute(tenantId, buyerId, executionPlan, claim.attempt().id(), claim.leaseToken());
                validateResult(executionPlan, result);
                return result;
            };
            CheckoutExecutionResult result = heartbeatRunner.execute(operation, () -> {
                Instant heartbeatAt = clock.instant();
                return leases.renew(claim.attempt().id(), tenantId, claim.leaseToken(),
                        heartbeatAt, heartbeatAt.plus(leaseDuration));
            }, heartbeatInterval);

            CheckoutAttempt current = attempts.findByTenantAndIdempotencyKey(
                    tenantId, buyerId, idempotencyKey).orElseThrow(
                    () -> new IllegalStateException("checkout attempt disappeared during execution"));
            if (current.status() == CheckoutAttemptStatus.STARTED) {
                CheckoutAttempt ordersCreated = current.ordersCreated(laterThan(current.updatedAt()));
                current = leases.saveUnderLease(ordersCreated, current.version(), claim.leaseToken(), clock.instant());
            }
            CheckoutAttempt completed = current.complete(
                    requiredJson(codec.encodeResult(result), "encoded checkout result"),
                    laterThan(current.updatedAt()));
            leases.saveUnderLease(completed, current.version(), claim.leaseToken(), clock.instant());
            return result;
        } catch (RuntimeException failure) {
            try {
                CheckoutAttempt current = attempts.findByTenantAndIdempotencyKey(
                        tenantId, buyerId, idempotencyKey).orElse(null);
                if (current != null && (current.status() == CheckoutAttemptStatus.STARTED
                        || current.status() == CheckoutAttemptStatus.ORDERS_CREATED)) {
                    CheckoutAttempt failed = current.fail("CHECKOUT_EXECUTION_FAILED",
                            safeMessage(failure), laterThan(current.updatedAt()));
                    leases.saveUnderLease(failed, current.version(), claim.leaseToken(), clock.instant());
                }
            } catch (RuntimeException persistenceFailure) {
                failure.addSuppressed(persistenceFailure);
            }
            throw failure;
        } finally {
            leases.release(claim.attempt().id(), tenantId, claim.leaseToken());
        }
    }

    private Instant laterThan(Instant previous) {
        Instant now = clock.instant();
        return now.isAfter(previous) ? now : previous.plusNanos(1);
    }

    private static void validateResult(CheckoutPlan plan, CheckoutExecutionResult result) {
        Objects.requireNonNull(result, "checkout execution result");
        Set<String> expected = new HashSet<>();
        plan.sellerOrders().forEach(o -> expected.add(o.sellerPartyId() + ":" + o.orderId()));
        Set<String> actual = new HashSet<>();
        result.sellerOrders().forEach(o -> actual.add(o.sellerPartyId() + ":" + o.orderId()));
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

    private static Duration positive(Duration value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isZero() || value.isNegative()) throw new IllegalArgumentException(name + " must be positive");
        return value;
    }

    private static String safeMessage(RuntimeException failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) return failure.getClass().getSimpleName();
        return message.length() > 1900 ? message.substring(0, 1900) : message;
    }
}
