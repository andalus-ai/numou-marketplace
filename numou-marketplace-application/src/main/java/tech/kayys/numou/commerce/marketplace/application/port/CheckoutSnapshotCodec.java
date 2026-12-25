package tech.kayys.numou.commerce.marketplace.application.port;

import tech.kayys.numou.commerce.marketplace.domain.CheckoutPlan;
import tech.kayys.numou.commerce.marketplace.application.port.CheckoutExecutionResult;

/**
 * Host-provided, versioned JSON codec for durable checkout snapshots.
 * Implementations must be deterministic: encoding the same semantic value must produce
 * the same canonical JSON so an idempotency key cannot be rebound to a changed request.
 */
public interface CheckoutSnapshotCodec {
    String encodePlan(CheckoutPlan plan);
    CheckoutPlan decodePlan(String json);
    String encodeResult(CheckoutExecutionResult result);
    CheckoutExecutionResult decodeResult(String json);
}
