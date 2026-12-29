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

/** Claims and resumes abandoned checkout attempts. Schedule from the host runtime/Gamelan. */
public final class MarketplaceCheckoutRecoveryService {
    private final CheckoutAttemptLeaseRepository leases;
    private final CheckoutAttemptRepository attempts;
    private final CheckoutExecutionPort execution;
    private final CheckoutSnapshotCodec codec;
    private final CheckoutLeaseHeartbeatRunner heartbeatRunner;
    private final Clock clock;
    private final Duration leaseDuration;
    private final Duration heartbeatInterval;
    private final int maxAttempts;

    public MarketplaceCheckoutRecoveryService(CheckoutAttemptLeaseRepository leases,
            CheckoutAttemptRepository attempts, CheckoutExecutionPort execution,
            CheckoutSnapshotCodec codec, CheckoutLeaseHeartbeatRunner heartbeatRunner,
            Clock clock, Duration leaseDuration, Duration heartbeatInterval, int maxAttempts) {
        this.leases = Objects.requireNonNull(leases);
        this.attempts = Objects.requireNonNull(attempts);
        this.execution = Objects.requireNonNull(execution);
        this.codec = Objects.requireNonNull(codec);
        this.heartbeatRunner = Objects.requireNonNull(heartbeatRunner);
        this.clock = Objects.requireNonNull(clock);
        this.leaseDuration = positive(leaseDuration, "leaseDuration");
        this.heartbeatInterval = positive(heartbeatInterval, "heartbeatInterval");
        if (heartbeatInterval.compareTo(leaseDuration) >= 0)
            throw new IllegalArgumentException("heartbeatInterval must be shorter than leaseDuration");
        if (maxAttempts < 1) throw new IllegalArgumentException("maxAttempts must be positive");
        this.maxAttempts = maxAttempts;
    }

    /** Returns true when an attempt was claimed and processed; false when no work is currently due. */
    public boolean recoverOne(String workerId) {
        Instant now = clock.instant();
        Optional<CheckoutAttemptLeaseRepository.Claim> optional = leases.claimNext(
                workerId, now, now.plus(leaseDuration), maxAttempts);
        if (optional.isEmpty()) return false;
        CheckoutAttemptLeaseRepository.Claim claim = optional.get();
        CheckoutAttempt attempt = claim.attempt();
        // Keep the claimed snapshot effectively final for the heartbeat-wrapped operation.
        CheckoutAttempt claimedAttempt = attempt;
        try {
            CheckoutPlan plan = Objects.requireNonNull(codec.decodePlan(claimedAttempt.checkoutPlanJson()));
            Callable<CheckoutExecutionResult> operation = () -> {
                CheckoutExecutionResult result = execution.execute(
                        claimedAttempt.tenantId(), claimedAttempt.buyerPartyId(), plan,
                        claimedAttempt.id(), claim.leaseToken());
                validateResult(plan, result);
                return result;
            };
            CheckoutExecutionResult result = heartbeatRunner.execute(operation, () -> {
                Instant heartbeatAt = clock.instant();
                return leases.renew(claimedAttempt.id(), claimedAttempt.tenantId(), claim.leaseToken(),
                        heartbeatAt, heartbeatAt.plus(leaseDuration));
            }, heartbeatInterval);

            if (attempt.status() == CheckoutAttemptStatus.STARTED) {
                CheckoutAttempt ordersCreated = attempt.ordersCreated(laterThan(attempt.updatedAt()));
                attempt = leases.saveUnderLease(ordersCreated, attempt.version(), claim.leaseToken(), clock.instant());
            }
            CheckoutAttempt completed = attempt.complete(
                    requiredJson(codec.encodeResult(result)), laterThan(attempt.updatedAt()));
            leases.saveUnderLease(completed, attempt.version(), claim.leaseToken(), clock.instant());
            return true;
        } catch (RuntimeException failure) {
            if (claim.attemptNumber() >= maxAttempts) {
                try {
                    CheckoutAttempt failed = attempt.fail("CHECKOUT_RECOVERY_EXHAUSTED",
                            safeMessage(failure), laterThan(attempt.updatedAt()));
                    leases.saveUnderLease(failed, attempt.version(), claim.leaseToken(), clock.instant());
                } catch (RuntimeException persistenceFailure) {
                    failure.addSuppressed(persistenceFailure);
                }
            }
            throw failure;
        } finally {
            leases.release(claimedAttempt.id(), claimedAttempt.tenantId(), claim.leaseToken());
        }
    }

    private Instant laterThan(Instant previous) {
        Instant now = clock.instant();
        Instant candidate = (now.isAfter(previous) ? now : previous)
                .truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        return candidate.isAfter(previous) ? candidate : previous.plusNanos(1_000);
    }

    private static void validateResult(CheckoutPlan plan, CheckoutExecutionResult result) {
        Objects.requireNonNull(result, "checkout execution result");
        Set<String> expected = new HashSet<>();
        plan.sellerOrders().forEach(o -> expected.add(o.sellerPartyId() + ":" + o.orderId()));
        Set<String> actual = new HashSet<>();
        result.sellerOrders().forEach(o -> actual.add(o.sellerPartyId() + ":" + o.orderId()));
        if (actual.size() != result.sellerOrders().size() || !actual.equals(expected))
            throw new IllegalStateException("recovery returned incomplete or unexpected seller orders");
    }

    private static String requiredJson(String value) {
        if (value == null || value.isBlank() || !value.stripLeading().startsWith("{"))
            throw new IllegalArgumentException("encoded checkout result must be a JSON object");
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
