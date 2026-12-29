# Numou Marketplace

Standalone capability for multi-seller marketplace discovery and transaction orchestration.

## Ownership
- Marketplace owns seller listings, storefront presentation/lifecycle, discovery metadata and projections, buyer carts, and checkout coordination.
- Commerce Offering/Product owns canonical sellable definitions; Pricing owns price books, quote calculation, discounts, and quote validity; Inventory owns stock and reservations.
- Party/Identity owns seller identity, KYC, buyer identity, and tenant membership. Document owns media binaries. Fulfillment owns delivery execution.
- Finance owns commissions accounting, seller payables, settlement, payout, holds, refunds, chargebacks, and reconciliation. Marketplace stores references; it must not create a parallel wallet or ledger.
- Orders remain seller-scoped. A buyer cart may span sellers, but checkout decomposes it into exactly one seller order per seller.

## Implemented foundation
- MarketplaceListing references canonical offering and price-book IDs and owns descriptive content plus DRAFT/PUBLISHED/PAUSED/ARCHIVED visibility transitions.
- MarketplaceStorefront owns seller-facing presentation, a tenant-scoped slug, and DRAFT/ACTIVE/SUSPENDED/ARCHIVED lifecycle. Seller identity and verification remain Party-owned; logo binaries remain Document-owned.
- MarketplaceDiscoveryApplicationService accepts normalized text/category/seller filters, bounded pagination, and explicit sorting. Its adapter is search-engine-neutral and must enforce trusted tenant scope and published/visible listing filters.
- Discovery cards are read models only. They do not claim authoritative price, availability, seller verification, or offering data; those are resolved from their owning capabilities.
- MarketplaceCart supports buyer-scoped cart mutation, quote-stable line merging, and a persisted checkout-pending lifecycle.
- CheckoutPlan deterministically groups cart lines by seller and produces one seller-scoped order draft per seller.
- MarketplaceCheckoutApplicationService resolves tenant and buyer from trusted context, persists CHECKOUT_PENDING before execution, and resumes pending checkout using stable seller order IDs.
- `CheckoutExecutionPort` is an integration boundary. `MarketplaceCheckoutExecutionCoordinator` implements it through three explicit public ports: `CheckoutPricingPort`, `CheckoutInventoryReservationPort`, and `CheckoutSellerOrderPort`.
- Checkout revalidates every cart line against an authoritative Pricing quote, including quote identity, seller/offering identity, quantity, currency, validity window, and complete line coverage. Stale or mismatched quotes fail before Inventory is called.
- Inventory reservations are acquired for every seller order before any seller order is created. Reservation idempotency keys are stable per tenant + cart + seller order. Seller-order creation then uses a separate stable idempotency key and carries the reservation reference plus immutable priced line snapshots.
- The order adapter must persist the reservation reference and quote snapshot alongside the seller-scoped order (or an equivalent auditable reference). Marketplace stores only returned order references; it does not own stock or money.
- If execution fails after reservations or some seller orders have been created, do not blindly release reservations: the outcome may be uncertain. Retry with the same keys and reconcile authoritative Inventory/Order state; reservations should have bounded expiry and an owning-domain release/reconciliation workflow.
- Checkout completion verifies that the adapter returns exactly the planned seller/order pairs; incomplete, duplicate, or unexpected results do not mark the cart completed.
- `CheckoutAttempt` records the durable request identity, immutable checkout-plan JSON snapshot, lifecycle status, version, result, and failure metadata. `CheckoutAttemptRepository.createOrLoad` makes retries resolve to the same attempt by tenant + cart and tenant + buyer + idempotency key.
- `JdbcCheckoutAttemptRepository` persists attempts in PostgreSQL with tenant-scoped uniqueness, optimistic version checks, and a recovery index for non-terminal attempts. The caller must replay the stored plan snapshot for an existing attempt rather than rebuilding it from a mutable cart.
- `MarketplaceOrder` models the seller-scoped commercial order lifecycle (`CREATED` → `SUBMITTED` → seller decision → fulfillment request/completion or cancellation). Mixed-seller lines and mixed currencies are rejected; payment, stock, and shipment states remain externally owned.
- `MarketplaceOrderApplicationService` derives tenant and actor from the existing `MarketplaceTenantContext` and `MarketplaceActorContext` ports; create/use-case methods no longer accept caller-supplied tenant or actor identifiers.
- Order creation requires a tenant-scoped idempotency key. A canonical SHA-256 fingerprint binds the key to the buyer, currency, and immutable line snapshot; same-key/same-request retries return the original order, while changed payloads fail with an idempotency conflict.
- `JdbcMarketplaceOrderRepository` claims the idempotency key and inserts the order header and lines in one database transaction. PostgreSQL uniqueness and `ON CONFLICT` serialize concurrent claims.
- `JdbcMarketplaceOrderRepository` persists order headers and immutable line snapshots in one transaction. Reads always include tenant + order predicates; lifecycle writes use a database compare-and-set on tenant + order + expected status.
- V3 creates seller-scoped order tables and indexes.
- V4 adds tenant-scoped idempotency claims with unique key and order constraints, linked to the persisted order by a tenant-aware foreign key. A composite tenant/order/seller foreign key prevents a line from being persisted under a different seller than its order. Order lines are immutable after creation.

## Required adapter guarantees
1. Enforce tenant predicates and optimistic locking on aggregate writes.
2. Validate listing publication, price quote freshness, currency/region rules, and inventory availability at checkout; never trust cart or search snapshots as authoritative.
3. Execute checkout idempotently by tenant + cart, using the order-level idempotency boundary for each deterministic seller order. A retry must return the same seller orders, not duplicate them.
4. Do not capture payment or commit inventory before relevant reservation/authorization steps succeed.
5. Keep each seller order independently fulfillable, cancellable, refundable, and reconcilable.
6. Enforce tenant-scoped unique storefront slugs and one storefront per seller/tenant with database constraints, not only application checks.

## Pricing and Inventory checkout preparation
- `PricingQuoteValidationPort` is an anti-corruption boundary to Numou Pricing. Checkout validates each quote against trusted tenant, buyer, seller, offering, quantity, and checkout time; the response must match the request and remain valid. Marketplace stores quote identity/version/expiry references only and never calculates or persists authoritative monetary values.
- `InventoryReservationPort` delegates stock reservation and release to Numou Inventory. Reservations are seller-scoped and use a deterministic idempotency key derived from the durable checkout-attempt ID and seller ID, so retries must return the original reservation rather than allocate duplicate stock.
- `MarketplaceCheckoutPreparationService` validates all quotes before requesting any reservation, then reserves inventory once per seller order. If a later reservation fails, it releases earlier reservations in reverse order; compensation failures are attached to the original failure for recovery/diagnostics.
- The preparation result contains only external quote and reservation references. `CheckoutExecutionResult` now carries these references alongside seller-order references; the host's versioned `CheckoutSnapshotCodec.encodeResult/decodeResult` must serialize and restore the preparation payload in the durable result JSON. This makes completed-attempt replay return the same references. Production adapters must still reconcile by the stable attempt ID after a crash before result persistence, and release reservations if downstream order creation cannot proceed. Because process failure can interrupt compensation, Inventory adapters must support idempotent reserve/release and lookup/reconciliation by idempotency key.
- Pricing and Inventory remain authoritative for quote validity, price, stock, reservation status, and expiry. Marketplace must not create a shadow price calculator, stock balance, or reservation ledger.

## PostgreSQL infrastructure
- `numou-marketplace-infrastructure` contains JDBC adapters and Flyway migrations; it depends on application/domain contracts and does not introduce framework coupling into those modules.
- `V1__marketplace_storefront_listing_and_discovery.sql` creates tenant-scoped storefront/listing tables, database uniqueness constraints, a PostgreSQL full-text search projection, and an outbox table.
- JDBC repository updates use `updated_at` compare-and-swap tokens supplied by the application service. Stale writes fail with `MarketplaceOptimisticLockException`.
- Discovery queries always bind trusted tenant scope and join only PUBLISHED listings belonging to ACTIVE storefronts. Search projections are read-only/non-authoritative.
- The outbox schema supports same-transaction domain-event writes through `JdbcMarketplaceTransaction` and `JdbcMarketplaceLifecycleWriter`.
- Apply migrations through Flyway using the infrastructure module's migration location (`classpath:db/migration`). Supply the `DataSource` and register the JDBC adapters in the host runtime.

## Transactional outbox infrastructure
- V2 adds lease ownership, lease expiry, retry scheduling, and bounded diagnostic error storage to the outbox.
- `JdbcMarketplaceTransaction` runs work on one JDBC connection; `JdbcMarketplaceLifecycleWriter` updates a listing/storefront with optimistic compare-and-swap and appends its event before the same commit.
- `JdbcMarketplaceOutboxStore.claim` uses PostgreSQL `FOR UPDATE SKIP LOCKED` and commits a lease before external publication. Expired leases can be reclaimed after worker failure.
- `MarketplaceOutboxDispatcher` publishes outside the database transaction, marks delivery only when the lease token still matches, and schedules capped exponential retries. Publisher implementations must be idempotent by event ID (at-least-once delivery).
- Event payloads are versioned by `eventType` (for example, `marketplace.listing.published.v1`); keep them tenant-scoped and free of secrets or authoritative pricing/inventory data. `MarketplaceEventContract` validates known event names and supported schema versions; unknown event types and unsupported versions fail closed rather than being interpreted as an older contract.
- `MarketplaceLifecycleEventWriter` is the application port for atomic listing/storefront transitions. Inject `JdbcMarketplaceLifecycleWriter` through the lifecycle services' event-writer constructor; the compatibility constructors retain repository-only behavior and do not emit outbox events.
- The JDBC writer creates versioned event envelopes and persists them with the aggregate update on the same connection. The dispatcher can use `JdbcMarketplaceDiscoveryProjectionConsumer` as its publisher for the six listing/storefront visibility event types.
- The projection consumer re-reads source listing/storefront rows (never trusting event payload content), upserts visible listings, and removes rows when a listing is paused/archived or its storefront is not active. Its `marketplace-discovery-projection-v1` inbox receipt and projection mutation share one JDBC transaction, so duplicate delivery is a no-op and a failed projection rolls back its receipt.
- V8 creates `marketplace_inbox`, keyed by consumer name + event ID. Subscribers must insert the receipt and apply their local side effect on the same connection/transaction through `JdbcMarketplaceInboxStore.processOnce`; do not commit the receipt before the side effect. Different consumers maintain independent receipts. Keep inbox retention aligned with the maximum replay/redelivery horizon.
- The host runtime supplies dispatcher scheduling, database wiring, and any additional event subscribers. Keep the dispatcher and projection consumer in the infrastructure layer.

## Durable checkout attempts
- V5 creates `marketplace_checkout_attempt`, enforcing one attempt per tenant/cart and one use of an idempotency key per tenant/buyer.
- Attempt states are `STARTED`, `ORDERS_CREATED`, `COMPLETED`, and `FAILED`; retries retain the same attempt and idempotency identity while incrementing the version.
- The persisted plan is an immutable JSON snapshot. The repository returns the existing snapshot on duplicate create/load instead of replacing it with newer cart contents.
- Attempt updates use compare-and-set on tenant + attempt ID + expected version.
- V6 adds worker lease owner/token/expiry and bounded lease-attempt counters. `JdbcCheckoutAttemptLeaseRepository` atomically claims due attempts with PostgreSQL `FOR UPDATE SKIP LOCKED`, renews only a still-live matching token, and releases only the lease owned by that token.
- `MarketplaceCheckoutRecoveryService.recoverOne` claims one abandoned attempt, replays its persisted plan snapshot, validates the complete seller-order set, and persists completion. Failed recovery attempts remain eligible after lease expiry until the configured claim limit; the final failure is recorded as `CHECKOUT_RECOVERY_EXHAUSTED`.
- The host runtime (or Gamelan scheduler) owns worker scheduling, worker identity, lease duration, heartbeat interval, and max attempts. `CheckoutLeaseHeartbeatRunner` is used by both synchronous checkout and recovery; `ScheduledCheckoutLeaseHeartbeatRunner` provides a `ScheduledExecutorService` adapter while the host owns the executor lifecycle. It interrupts/fails the operation when renewal returns false or throws.
- Synchronous checkout claims the exact persisted attempt before invoking downstream execution. Failed-attempt retry is performed atomically with lease acquisition, so competing requests cannot both reopen the same failed attempt.
- Checkout lifecycle writes after claim are fenced by the active lease token (`saveUnderLease`) as well as the aggregate version. A worker that loses its lease cannot mark another worker's attempt failed or completed.
- Downstream order/reservation/payment adapters must remain idempotent because lease expiry can still cause at-least-once replay.

## Checkout capability integration contracts
- `CheckoutPricingPort` returns authoritative, time-bounded priced line snapshots; it does not delegate price calculation to Marketplace.
- `CheckoutInventoryReservationPort` reserves stock per seller order using an idempotency key and returns only a reservation reference/status/expiry.
- `CheckoutSellerOrderPort` creates or retrieves one authoritative seller order idempotently and receives priced order-line snapshots plus the Inventory reservation reference.
- `MarketplaceCheckoutExecutionCoordinator` sequences Pricing validation, all seller reservations, then seller-order creation. It deliberately does not capture payment or release reservations after ambiguous partial failures.
- Host adapters must implement transactional outbox/inbox or equivalent durable delivery, propagate tenant context, and make repeated calls with identical keys return the original result.

## Checkout seller-order adapter
- `MarketplaceCheckoutSellerOrderAdapter` implements the checkout seller-order port using Marketplace's own `MarketplaceOrderApplicationService`; it does not introduce a second Order owner.
- Checkout order creation accepts the deterministic seller-order ID from the persisted checkout plan and validates the supplied tenant/buyer against trusted execution contexts.
- The order aggregate and PostgreSQL adapter persist Pricing quote and Inventory reservation references alongside the immutable priced line snapshot. Both references participate in the tenant-scoped idempotency fingerprint and are returned on replay.
- Flyway V7 adds nullable checkout-reference columns for backward compatibility with non-checkout orders and enforces that the two references are supplied together.
## Host adapter readiness
- See [Checkout host-adapter readiness](docs/checkout-host-adapter-readiness.md) for the verified Pricing, Inventory, and seller-order API mappings, current integration gaps, ownership rules, and required conformance evidence.
- The current Pricing API resolves a single offering and does not yet issue Marketplace's durable multi-line time-bounded quote contract. Inventory already exposes tenant-scoped idempotent reservation/recovery operations, but the host must resolve commercial offerings to inventory item/warehouse/UOM references. Marketplace remains the seller-order owner; its checkout adapter must align deterministic planned order IDs and persist quote/reservation references atomically.
- Do not claim concrete production adapters exist until the owner APIs are reconciled and the reusable contract suites run against real adapters and persistence.

## Reusable adapter contract tests
- `numou-marketplace-contract-tests` publishes abstract JUnit 5 contract suites as a Maven test-jar; host adapters can consume it with `type=test-jar`, `classifier=tests`, and test scope without adding runtime coupling.
- Extend `CheckoutPricingContract` against the real Pricing adapter to verify complete, valid quote responses and exact requested-line identity.
- Extend `CheckoutInventoryReservationContract` against the real Inventory adapter to verify same-key replay returns the original reservation and changed-payload key reuse conflicts.
- Extend `CheckoutSellerOrderContract` against the real Order adapter to verify same-key replay returns the original seller order and changed-payload key reuse conflicts.
- These suites are adapter-owned tests, not fake implementations. Run them with isolated real persistence (prefer PostgreSQL/Testcontainers where applicable), then add concurrency, transaction rollback, tenant isolation, expiry, and crash-recovery tests specific to each adapter.
- The contract test module is test-only and does not become a runtime dependency of Marketplace.

## PostgreSQL integration tests
- Infrastructure integration tests use Testcontainers with PostgreSQL 16 and apply the real Flyway migrations before exercising JDBC adapters.
- Coverage includes aggregate/outbox atomic commit and rollback, competing outbox workers, expired-lease recovery and stale-token rejection, retry scheduling/attempt counts, tenant isolation, and discovery projection visibility/removal. Checkout lease tests additionally exercise simultaneous synchronous claims (exactly one winner), concurrent recovery workers claiming distinct attempts, heartbeat extension, expiry/reclaim, stale-token write/release fencing, and retry exhaustion.
- Run with `mvn --batch-mode -pl numou-marketplace-infrastructure -am verify`. Docker is required; the Testcontainers suite is configured to skip when Docker is unavailable.
- GitHub Actions runs the Maven reactor on pull requests and pushes to `main`; its Ubuntu runner provides Docker for Testcontainers.

## Next slices
1. Add a concrete host composition adapter that overrides the attempt-aware execution method, invokes Pricing/Inventory preparation before seller-order creation, and configures a versioned result codec that round-trips preparation references.
2. Add PostgreSQL integration tests for competing synchronous checkout claims, lease expiry, heartbeat renewal, stale-token fencing, and retry exhaustion.
3. Extend event contract compatibility and inbox retention/operations for external subscribers.
4. Add versioned REST contracts, taxonomy synchronization, featured collections, and observability.
