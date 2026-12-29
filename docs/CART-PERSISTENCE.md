# Marketplace cart persistence and checkout lifecycle

## Persistence boundary

`MarketplaceCartRepository` is implemented by `JdbcMarketplaceCartRepository` with tenant/buyer-scoped reads and atomic header/line writes.

- `save(cart)` is insert-only.
- `save(cart, expectedUpdatedAt)` is an optimistic update; the prior timestamp must match and the new timestamp must advance.
- Header status and the complete immutable line snapshot are written in one PostgreSQL transaction.
- Cart lines retain listing, offering, seller, quote, quantity, and optional opaque `configurationRef`.
- The database enforces tenant/cart/listing uniqueness and buyer-scoped cart ownership.
- Timestamps advance at PostgreSQL microsecond precision so timestamp CAS remains effective even with a fixed or coarse application clock.

## Application lifecycle

`MarketplaceCartApplicationService` derives tenant and buyer from trusted execution contexts for every operation.

1. `createCart` creates an ACTIVE cart.
2. Add, replace, quantity, and remove operations load the trusted cart and save with the loaded `updatedAt` as the CAS token.
3. `beginCheckout` persists CHECKOUT_PENDING before returning the seller-partitioned `CheckoutPlan`.
4. Seller order IDs are deterministic from tenant + cart + seller, so recreating the plan after a process restart yields the same order identities.
5. `resumeCheckout` reconstructs the plan from a persisted CHECKOUT_PENDING cart without mutating it.
6. The host passes that plan to `MarketplaceCheckoutAttemptApplicationService`. Only after it returns the complete validated seller-order set should the host call `completeCheckout`.
7. `completeCheckout` is safe to retry if the attempt completed but the cart transition response was lost. Failed/incomplete attempts leave the cart CHECKOUT_PENDING and recoverable; do not silently reset it to ACTIVE.

A cart must not become CHECKED_OUT merely because a checkout attempt was started or a downstream seller order was partially created.

## Configuration preservation

The cart line's opaque `configurationRef` is persisted and rehydrated unchanged. Marketplace does not store selected options or specification aggregates. See `CHECKOUT-CONFIGURATION-REFERENCE.md` for the required tenant-aware Configuration validation gate.
