# Repository Guidance

## Purpose
This repository owns the Numou Marketplace capability. Keep it independently buildable and deployable; do not couple its domain model to the Commerce aggregator.

## Architecture rules
- Keep domain modules free of framework, transport, persistence, and other service dependencies.
- Separate domain, application ports/use cases, and infrastructure/adapters.
- Derive tenant and actor identity from trusted execution/security context, never caller-supplied tenant fields.
- Enforce tenant predicates in persistence queries and use optimistic concurrency for aggregate writes.
- Use idempotency for externally retried commands and transactional outbox for integration events.
- Do not duplicate Offering/Product, Pricing, Inventory, Party/Identity, Fulfillment, Finance, Document, or Access Control ownership.
- Finance owns money, commissions accounting, settlement, seller payables, payout, holds, refunds, and reconciliation. Marketplace stores references and orchestration state only.
- Preserve seller-scoped order invariants. Multi-seller carts must split into seller orders through explicit checkout orchestration.
- Storefront slugs are unique within a tenant; enforce uniqueness and one storefront per seller/tenant in persistence as well as application checks.
- Discovery adapters must apply trusted tenant scope and published/visible listing filters. Caller filters must never override tenant scope.
- Discovery projections are non-authoritative: resolve current price, availability, seller verification, and canonical offering data from their owning capabilities.
- Prefer existing Numou capabilities and contracts before introducing new abstractions.

## Modules
- numou-marketplace-domain: pure marketplace domain model.
- numou-marketplace-application: use cases and outbound ports.
- Cart checkout may span sellers, but order drafts must be partitioned into exactly one order per seller. Stable order IDs must be derived from tenant + cart + seller so retries can resume without duplication.
- Persist CHECKOUT_PENDING before invoking downstream checkout execution. Do not mark a cart CHECKED_OUT until the execution adapter returns the complete expected seller-order set.
- Checkout adapters own idempotent downstream execution, Pricing quote validation, Inventory reservations, and outbox/inbox recovery; Marketplace owns orchestration only. Payment authorization/capture, settlement, seller payables, and ledger state remain Finance-owned.
- numou-marketplace-infrastructure: PostgreSQL JDBC adapters and Flyway migrations. Keep SQL and framework dependencies here.
- Cart persistence, optimistic update semantics, checkout-key binding, and attempt orchestration are documented in `docs/CART-PERSISTENCE.md`.
- Durable checkout-attempt lifecycle event contracts and transaction guarantees are documented in `docs/CHECKOUT-ATTEMPT-OUTBOX.md`.
- Repository save operations use the prior aggregate `updated_at` as an optimistic compare-and-swap token; null is reserved for inserts.
- Discovery SQL must always bind trusted tenant scope and expose only PUBLISHED listings for ACTIVE storefronts. Search projections are not authoritative source data.
- Outbox rows must eventually be inserted in the same database transaction as the aggregate change; never publish integration events before commit.

## Quality gates
- Add tests for domain transitions, tenant isolation, authorization, idempotency, concurrency, and outbox recovery.
- Keep APIs versioned and integration contracts documented.
- Checkout configuration references and their production gate are documented in `docs/CHECKOUT-CONFIGURATION-REFERENCE.md`; product/UOM-to-Inventory mapping is documented in `docs/CHECKOUT-PRODUCT-INVENTORY-MAPPING.md`.
- Do not claim a build or test passed unless it was actually run.

- Production lifecycle service wiring must inject `MarketplaceLifecycleEventWriter`; repository-only compatibility constructors do not emit integration events.
- Discovery projection consumers must re-read tenant-scoped authoritative rows, and only index PUBLISHED listings whose seller storefront is ACTIVE. Projection handlers must be idempotent.
