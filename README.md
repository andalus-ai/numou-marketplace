# Numou Marketplace

Standalone capability for multi-seller marketplace discovery and transaction orchestration.

## Ownership
- Marketplace owns seller listings, discovery metadata, storefront configuration, buyer carts, checkout coordination, and marketplace discovery projections.
- Commerce Offering/Product owns canonical sellable definitions; Pricing owns price books, quote calculation, discounts, and quote validity; Inventory owns stock, reservations, and release/commit.
- Party/Identity owns seller identity, KYC, buyer identity, and tenant membership. Document owns media binaries. Fulfillment owns delivery execution.
- Finance owns commissions accounting, seller payables, settlement, payout, holds, refunds, chargebacks, and reconciliation. Marketplace stores references; it must not create a parallel wallet or ledger.
- Orders remain seller-scoped. A buyer cart may span sellers, but checkout decomposes it into exactly one seller order per seller.

## Implemented foundation
- `MarketplaceListing` references canonical offering and price-book IDs and owns descriptive content plus DRAFT/PUBLISHED/PAUSED/ARCHIVED visibility transitions.
- `MarketplaceCart` supports buyer-scoped cart mutation, quote-stable line merging, and a persisted checkout-pending lifecycle.
- `CheckoutPlan` deterministically groups cart lines by seller and produces one seller-scoped order draft per seller.
- `MarketplaceCheckoutApplicationService` resolves tenant and buyer from trusted context, persists CHECKOUT_PENDING before execution, and resumes pending checkout using stable seller order IDs.
- `CheckoutExecutionPort` is an integration boundary. Its adapter must enforce idempotency by tenant + cart, create orders in the authoritative order capability, coordinate downstream inventory/payment workflows, and use an outbox/inbox for reliable recovery.
- Checkout completion verifies that the adapter returns exactly the planned seller/order pairs; incomplete, duplicate, or unexpected results do not mark the cart completed.

## Required adapter guarantees
1. Enforce tenant and buyer predicates in cart persistence and optimistic locking on cart updates.
2. Validate listing publication, price quote freshness, currency/region rules, and inventory availability at checkout; never trust cart snapshots as authoritative.
3. Execute checkout idempotently by tenant + cart. A retry must return the same seller orders, not duplicate them.
4. Do not capture payment or commit inventory before the relevant reservation/authorization steps succeed.
5. Keep each seller order independently fulfillable, cancellable, refundable, and reconcilable.

## Next slices
1. Discovery projections and seller storefront configuration.
2. Concrete pricing/inventory/order adapters and a durable checkout saga/outbox.
3. PostgreSQL persistence, migrations, optimistic locking, and integration tests for tenant isolation and partial failure recovery.
4. Versioned REST/event contracts and observability.
