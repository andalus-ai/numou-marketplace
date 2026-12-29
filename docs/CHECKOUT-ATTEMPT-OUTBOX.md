# Checkout attempt lifecycle events

## Event contract

The durable checkout-attempt repository writes a transactional outbox event for each persisted state transition:

| Event | Transition |
|---|---|
| `marketplace.checkout-attempt.started.v1` | First successful attempt insert |
| `marketplace.checkout-attempt.orders-created.v1` | Seller-order execution reached the durable orders-created checkpoint |
| `marketplace.checkout-attempt.completed.v1` | The complete validated seller-order result was persisted |
| `marketplace.checkout-attempt.failed.v1` | The attempt was durably marked failed |
| `marketplace.checkout-attempt.retried.v1` | A failed attempt was claimed again and reset to STARTED |

The event envelope uses aggregate type `marketplace-checkout-attempt` and the attempt UUID as aggregate ID. Payload schema version 1 contains the attempt ID, cart ID, buyer party reference, status, monotonic attempt version, and failure code (when present). It deliberately omits raw checkout plans, payment data, and failure messages.

Event IDs are deterministic from attempt ID + attempt version + event type. Repeated create-or-load calls do not append duplicate STARTED events.

## Transactional guarantees

- First attempt insert and STARTED outbox append share one PostgreSQL transaction.
- Leased attempt state update and its event append share one PostgreSQL transaction.
- FAILED → STARTED retry transition and RETRIED event append share one PostgreSQL transaction.
- A stale lease, version conflict, unsupported event type, or outbox insert failure rolls back the attempt state change.
- Lease acquisition/renewal/release without a business state transition does not publish a lifecycle event.

The existing outbox dispatcher remains responsible for leasing, publishing, retrying, and marking these events. Consumers must be idempotent by event ID and validate the versioned envelope.

## Seller-partition events

The seller checkpoint repository also emits its own versioned aggregate events:

| Event | Transition |
|---|---|
| `marketplace.checkout-seller-progress.quoted.v1` | First durable quote checkpoint for a seller partition |
| `marketplace.checkout-seller-progress.reserved.v1` | Inventory reservation reference persisted |
| `marketplace.checkout-seller-progress.order-created.v1` | Seller-order create-or-get result checkpointed |

These events use aggregate type `marketplace-checkout-seller-progress` and the progress UUID as aggregate ID. Payload schema version 1 carries attempt/cart/seller-order references, seller party, Pricing quote reference, Inventory reservation reference, status, and version. Creation replay does not duplicate QUOTED; stale lease/version writes do not append events.

The seller checkpoint transition and its outbox append share one PostgreSQL transaction. A failed outbox append rolls back the checkpoint update. The parent attempt lifecycle stream remains separate and can be correlated through checkoutAttemptId.

## Scope

These Marketplace events are orchestration/audit signals, not replacements for downstream Pricing, Inventory, and Order domain events.
