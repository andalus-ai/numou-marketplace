package tech.kayys.numou.commerce.marketplace.application.port;

import tech.kayys.numou.commerce.marketplace.domain.CheckoutSellerProgress;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Tenant-scoped seller-partition checkpoints. Updates must be fenced by the active
 * checkout-attempt lease and compare-and-swap the progress version.
 */
public interface CheckoutSellerProgressRepository {
    CheckoutSellerProgress createOrLoad(CheckoutSellerProgress progress);

    Optional<CheckoutSellerProgress> find(String tenantId, UUID checkoutAttemptId, UUID sellerOrderId);

    List<CheckoutSellerProgress> findByAttempt(String tenantId, UUID checkoutAttemptId);

    CheckoutSellerProgress saveUnderLease(CheckoutSellerProgress progress, long expectedVersion,
                                          UUID leaseToken, Instant now);
}
