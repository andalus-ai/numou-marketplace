package tech.kayys.numou.commerce.marketplace.application.port;

import tech.kayys.numou.commerce.marketplace.domain.CheckoutAttempt;
import java.util.Optional;
import java.util.UUID;

/** Tenant-scoped durable checkout attempt store with idempotent creation and versioned updates. */
public interface CheckoutAttemptRepository {
    CheckoutAttempt createOrLoad(CheckoutAttempt attempt);
    Optional<CheckoutAttempt> findByTenantAndIdempotencyKey(String tenantId, String buyerPartyId, String idempotencyKey);
    CheckoutAttempt save(CheckoutAttempt attempt, long expectedVersion);
}
