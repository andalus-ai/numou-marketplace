package tech.kayys.numou.commerce.marketplace.application.port;

import tech.kayys.numou.commerce.marketplace.domain.CheckoutPlan;

/**
 * Host-provided, versioned JSON codec for durable checkout snapshots.
 * Implementations must be deterministic: encoding the same semantic value must produce
 * the same canonical JSON so an idempotency key cannot be rebound to a changed request.
 * Plan codecs must preserve each cart line's opaque configurationRef (null for legacy/simple
 * lines); old snapshots without this optional field must decode as null.
 *
 * Result codecs must round-trip both seller-order references and the optional
 * CheckoutExecutionResult.preparation payload (quote IDs/versions/validity and inventory
 * reservation IDs/status/expiry). Keep the JSON schema explicitly versioned and tolerate
 * older result versions that contain seller-order references only.
 */
public interface CheckoutSnapshotCodec {
    String encodePlan(CheckoutPlan plan);
    CheckoutPlan decodePlan(String json);
    String encodeResult(CheckoutExecutionResult result);
    CheckoutExecutionResult decodeResult(String json);
}
