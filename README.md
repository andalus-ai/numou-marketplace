# Numou Marketplace

Standalone capability for multi-seller marketplace discovery and transaction orchestration.

## Ownership
- Marketplace owns seller listings, discovery metadata, storefront configuration, cart/checkout orchestration, and seller-scoped marketplace order coordination.
- Commerce Offering/Product owns canonical sellable definitions; Pricing owns price books and calculations; Inventory owns stock and reservations.
- Party/Identity owns seller identity, KYC, and tenant membership. Document owns media binaries. Fulfillment owns delivery execution.
- Finance owns commissions accounting, seller payables, settlement, payout, holds, refunds, and reconciliation. Marketplace stores references; it must not create a parallel wallet or ledger.
- Marketplace orders remain seller-scoped. Multi-seller carts split into seller orders through explicit checkout orchestration.

## Foundation
MarketplaceListing references canonical offering and price-book IDs and owns descriptive content plus visibility transitions. Application use cases resolve tenant and actor from trusted context, authorize seller ownership through a port, and use tenant-scoped repository access.

## Next slices
1. Discovery projections and storefront configuration.
2. Idempotent cart and checkout orchestration with seller-order decomposition.
3. Inventory reservation and Finance orchestration via versioned contracts and outbox/inbox.
4. PostgreSQL adapters, optimistic locking, migrations, and integration tests.
