# Commerce-embedded Marketplace Consolidation

## Decision

`numou-marketplace` is the only canonical owner of Marketplace domain behavior, application use cases, persistence adapters, migrations, tests, and public integration contracts. The `numou-commerce/marketplace` tree is legacy migration input only and must not receive new capabilities.

Commerce retains generic Offering, Configuration, Pricing, Promotion, Affiliate, POS, Kiosk, and Omnichannel capabilities. It may depend on Marketplace contracts at composition boundaries, but it must not host Marketplace aggregates or orchestration.

## Inventory discovered in numou-commerce

The legacy tree contains 35 tracked files:

- **Domain (4):** `MarketplaceOrder`, `MarketplaceOrderLine`, `MarketplaceOrderStatus`, and `MarketplaceOrderTest`.
- **Application (17):** order lifecycle and idempotent creation services, request fingerprinting, authorization/repository ports, checkout state and status, inventory/payment ports, checkout coordinator/recovery service, payment capability adapter, and application tests.
- **PostgreSQL adapter (9):** order and checkout repositories, four SQL migrations, and PostgreSQL repository tests.
- **Build descriptors (4):** root and three module POMs.

The current standalone repository already owns listings, storefronts, discovery projections, buyer carts, multi-seller checkout planning, and an initial checkout orchestration service. The legacy tree therefore contains **complementary order lifecycle and durable checkout-saga work**, not a second listing/cart implementation.

## Target mapping

| Legacy source | Canonical destination | Migration treatment |
|---|---|---|
| `numou-marketplace-domain` | `numou-marketplace-domain` | Add seller-scoped order aggregate, line/value objects, statuses, and domain tests. |
| `numou-marketplace-application` | `numou-marketplace-application` | Add order lifecycle, idempotent order creation, authorization/repository ports, durable checkout state machine, recovery use case, and tests. Reconcile with the existing cart checkout coordinator; do not retain two public checkout entry points that compete for ownership. |
| `numou-marketplace-postgres-adapter` | `numou-marketplace-infrastructure` | Port JDBC repositories into the existing infrastructure module and align transaction/optimistic-lock conventions. Do not introduce a second persistence module. |
| Legacy Flyway V1–V4 | Existing infrastructure migration stream | Renumber after current V1/V2; inspect and reconcile schema names before applying. Never overwrite or reuse existing migration versions. |

## Required reconciliation before merging implementation

1. **Order ownership:** add seller-scoped order aggregate to Marketplace. One order contains exactly one seller's lines; a multi-seller cart produces one order per seller.
2. **Checkout orchestration:** keep one authoritative orchestration flow. Reuse the strongest parts of the legacy durable saga (idempotency, reservation recovery, payment outcome reconciliation, compensation) behind the existing Marketplace checkout application boundary.
3. **Money and inventory:** Marketplace coordinates capability ports only. Payment/Finance owns payment obligations and monetary state; Inventory owns reservations and stock. Never persist parallel balances or stock.
4. **Tenant and actor context:** replace caller-supplied tenant/actor trust with the current Numou Foundation execution context and trusted authorization ports where required. Keep tenant predicates in every persistence operation.
5. **Persistence:** enforce tenant-scoped unique idempotency keys and database-level compare-and-set/version constraints. A read-before-insert check alone is not concurrency-safe.
6. **Migrations:** current standalone infrastructure already has V1 storefront/listing/discovery and V2 outbox leases. Legacy order migrations named V1–V4 must be reviewed and rebased as subsequent migrations, with schema compatibility verified.
7. **Build boundary:** standalone Marketplace must remain buildable without inheriting the Commerce parent. Resolve shared Numou dependencies through published artifacts or explicit injectable ports; do not restore a source-tree dependency on `numou-commerce`.
8. **Evidence:** run module and repository builds plus PostgreSQL integration tests for tenant isolation, duplicate idempotency requests, conflicting fingerprints, concurrent order transitions, checkout retry/recovery, rollback, and compensation.

## Removal gate for the legacy tree

Do not delete `numou-commerce/marketplace` until every source/test/migration has a reviewed destination, the Marketplace build and PostgreSQL integration suite pass, and the Commerce reactor no longer references the legacy module. Once those gates pass, replace the legacy tree with a short pointer to this repository and retain the Git history.

## Implementation progress

- **Completed in this slice:** ported the seller-scoped `MarketplaceOrder` aggregate, immutable order-line snapshot, commercial lifecycle status, application service, authorization/repository ports, concurrency exception, and domain invariant tests into the existing standalone domain/application modules.
- **Not yet completed:** PostgreSQL order adapter, durable idempotent order creation, checkout saga reconciliation, migration rebasing, and deletion of the legacy Commerce tree.
- **Validation:** source and tests were committed to the consolidation branch. A Maven/Testcontainers run has not been executed in this environment; the PR CI must provide build evidence before merge.

The migration remains intentionally incomplete until the remaining persistence and checkout work is verified.
