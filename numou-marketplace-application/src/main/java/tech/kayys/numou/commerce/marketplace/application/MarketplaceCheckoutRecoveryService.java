package tech.kayys.numou.commerce.marketplace.application;

import tech.kayys.numou.commerce.marketplace.application.port.CheckoutAttemptLeaseRepository;
import tech.kayys.numou.commerce.marketplace.application.port.CheckoutAttemptRepository;
import tech.kayys.numou.commerce.marketplace.application.port.CheckoutExecutionPort;
import tech.kayys.numou.commerce.marketplace.application.port.CheckoutExecutionResult;
import tech.kayys.numou.commerce.marketplace.application.port.CheckoutSnapshotCodec;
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

/** Claims and resumes one abandoned checkout attempt. Schedule from the host runtime/Gamelan. */
public final class MarketplaceCheckoutRecoveryService {
    private final CheckoutAttemptLeaseRepository leases;
    private final CheckoutAttemptRepository attempts;
    private final CheckoutExecutionPort execution;
    private final CheckoutSnapshotCodec codec;
    private final Clock clock;
    private final Duration leaseDuration;
    private final int maxAttempts;

    public MarketplaceCheckoutRecoveryService(CheckoutAttemptLeaseRepository leases,
            CheckoutAttemptRepository attempts, CheckoutExecutionPort execution,
            CheckoutSnapshotCodec codec, Clock clock, Duration leaseDuration, int maxAttempts) {
        this.leases = Objects.requireNonNull(leases);
        this.attempts = Objects.requireNonNull(attempts);
        this.execution = Objects.requireNonNull(execution);
        this.codec = Objects.requireNonNull(codec);
        this.clock = Objects.requireNonNull(clock);
        this.leaseDuration = Objects.requireNonNull(leaseDuration);
        if (leaseDuration.isNegative() || leaseDuration.isZero())
            throw new IllegalArgumentException("leaseDuration must be positive");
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
        try {
            CheckoutPlan plan = Objects.requireNonNull(codec.decodePlan(attempt.checkoutPlanJson()));
            CheckoutExecutionResult result = execution.execute(attempt.tenantId(), attempt.buyerPartyId(), plan);
            validateResult(plan, result);
            if (attempt.status() == CheckoutAttemptStatus.STARTED) {
                CheckoutAttempt ordersCreated = attempt.ordersCreated(laterThan(attempt.updatedAt()));
                attempt = attempts.save(ordersCreated, attempt.version());
            }
            CheckoutAttempt completed = attempt.complete(
                    requiredJson(codec.encodeResult(result)), laterThan(attempt.updatedAt()));
            attempts.save(completed, attempt.version());
            return true;
        } catch (RuntimeException failure) {
            if (claim.attemptNumber() >= maxAttempts) {
                try {
                    CheckoutAttempt failed = attempt.fail("CHECKOUT_RECOVERY_EXHAUSTED",
                            safeMessage(failure), laterThan(attempt.updatedAt()));
                    attempts.save(failed, attempt.version());
                } catch (RuntimeException persistenceFailure) {
                    failure.addSuppressed(persistenceFailure);
                }
            }
            throw failure;
        } finally {
            leases.release(claim.attempt().id(), claim.attempt().tenantId(), claim.leaseToken());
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
            throw new IllegalStateException("recovery returned incomplete or unexpected seller orders");
    }

    private static String requiredJson(String value) {
        if (value == null || value.isBlank() || !value.stripLeading().startsWith("{"))
            throw new IllegalArgumentException("encoded checkout result must be a JSON object");
        return value;
    }

    private static String safeMessage(RuntimeException failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) return failure.getClass().getSimpleName();
        return message.length() > 1900 ? message.substring(0, 1900) : message;
    }
}
