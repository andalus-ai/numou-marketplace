package tech.kayys.numou.commerce.marketplace.application.port;

import tech.kayys.numou.commerce.marketplace.domain.CheckoutAttempt;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Atomic worker leases for checkout execution and recovery. */
public interface CheckoutAttemptLeaseRepository {
    Optional<Claim> claimNext(String workerId, Instant now, Instant leaseUntil, int maxAttempts);
    Optional<Claim> claimAttempt(String workerId, String tenantId, UUID attemptId,
                                 Instant now, Instant leaseUntil, int maxAttempts);
    boolean renew(UUID attemptId, String tenantId, UUID leaseToken, Instant now, Instant leaseUntil);\n    CheckoutAttempt saveUnderLease(CheckoutAttempt attempt, long expectedVersion, UUID leaseToken, Instant now);
    boolean release(UUID attemptId, String tenantId, UUID leaseToken);

    record Claim(CheckoutAttempt attempt, String workerId, UUID leaseToken,
                 Instant leaseUntil, int attemptNumber) { }
}
