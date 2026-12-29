# Checkout host-adapter readiness

## Purpose

Marketplace exposes checkout ports so a modular-monolith composition root or a service adapter can connect the authoritative Numou capabilities without importing their persistence models. This document records the verified current API shape and the gaps that must be closed before claiming that the three adapters are production-integrated.

This is an integration-readiness record, not a replacement domain model. Pricing remains owned by Commerce Pricing, stock and reservations by Supply Chain Inventory, and seller-scoped commercial orders by Marketplace.

## Verified ownership and current API shape

| Checkout concern | Owner | Verified current API |
|---|---|---|
| Price calculation | `numou-commerce/pricing` | `ResolvePriceQuery(PricingContext)` handled by `ResolvePriceHandler`; base price and option adjustments are resolved by `PriceBookPort` and `OptionPricePort`. |
| Stock and reservations | `numou-supply-chain/inventory` | `TenantScopedInventoryService.reserve(...)`, `findReservation(...)`, `findReservationByCommandKey(...)`, `releaseReservation...`; repository supports idempotent reservation creation and command-key recovery. |
| Seller-scoped order | `numou-marketplace` | `MarketplaceOrderApplicationService.create(idempotencyKey, lines, currency)` with trusted tenant/actor contexts and tenant-scoped idempotent persistence. |

The host composition layer is responsible for adapting these owner APIs to Marketplace's `CheckoutPricingPort`, `CheckoutInventoryReservationPort`, and `CheckoutSellerOrderPort`. Do not add duplicate pricing, inventory, or order aggregates to an integration module.

## Pricing adapter: required contract gap

The current Pricing query is a single-offering resolution request. `PricingContext` contains offering ID, quantity, optional customer reference, channel, validated configuration, and evaluation time. `ResolvePriceHandler` returns a `PriceResult` (base price, adjustments, final price).

That API does **not currently establish** all guarantees required by Marketplace's checkout quote port:

- a single immutable quote identity and explicit validity deadline;
- an atomic multi-line quote response;
- tenant and buyer scoping as part of the public pricing request/response;
- listing and seller identity correlation for every priced line;
- a persisted quote snapshot/retrieval or replay boundary.

A host adapter must not manufacture a quote ID or expiry around unrelated calls and present that as a Pricing-issued quote. The next Pricing capability change should add an owner-level quote use case/contract that accepts the complete checkout request, validates tenant/buyer scope, resolves all lines, persists or otherwise durably identifies the immutable result, and returns quote ID, version, currency, valid-until, and exact line identities. It should preserve the existing single-offering `ResolvePriceQuery` for existing consumers.

## Inventory adapter: available foundation and mapping gap

Inventory already has tenant-explicit reservation operations and durable idempotency/recovery seams:

- reservation creation can use an `InventoryCommandKey`;
- same-key recovery is exposed by `findReservationByCommandKey`;
- reservation lookup and release are tenant-scoped;
- the repository contract requires atomic idempotent reservation creation and payload conflict detection.

Marketplace's reservation request currently identifies lines by commercial offering ID and quantity. Inventory's reservation API requires inventory `ItemId`, `WarehouseId`, quantity, UOM, source reference, and expiry. Therefore the host needs an authoritative mapping/routing adapter from offering (and, where needed, variant/SKU/location policy) to inventory item, warehouse, and UOM.

Required mapping rules:

1. Resolve the mapping from the owning Product/Offering/catalog integration; never infer an Inventory item ID from an offering string.
2. Resolve the fulfilment warehouse/location using an explicit tenant/seller/channel policy; do not choose an arbitrary warehouse.
3. Derive a stable Inventory command key from the Marketplace checkout attempt and seller-order identity. Preserve it across retries.
4. Bind the canonical request fingerprint to item, warehouse, quantity, UOM, source reference, and expiry semantics. Same key with changed payload must conflict.
5. Translate Inventory's authoritative reservation lifecycle into Marketplace's narrow status vocabulary without treating an expired, released, or committed reservation as active.
6. Implement release and lookup/reconciliation using Inventory's tenant-scoped operations. Compensation after a timeout must first resolve the original command outcome.

Do not create a second reservation table or stock balance in Marketplace.

## Seller-order adapter: Marketplace owns the order

There is no separate standalone Order repository in the currently connected Numou workspace. Marketplace's own `MarketplaceOrder` is the seller-scoped commercial order aggregate. The host's `CheckoutSellerOrderPort` implementation should therefore compose Marketplace's existing order application service/persistence, not invent a parallel Order capability.

Before a concrete adapter can safely satisfy the current port, reconcile these contract differences:

- `CheckoutSellerOrderPort.SellerOrderCommand` supplies a deterministic `sellerOrderId`; `MarketplaceOrderApplicationService.create` currently generates a random aggregate UUID internally.
- The checkout port requires the returned order reference to match the planned seller-order ID.
- The checkout command carries Inventory reservation and Pricing quote references, but the current `MarketplaceOrderLine`/order persistence contract stores priced line fields and does not yet persist those preparation references as order-level audit fields.
- The service derives trusted tenant and actor context internally. The adapter must verify the command's tenant and buyer match those contexts; caller-supplied values must never override authenticated context.

The required follow-up is a deliberate versioned order application/persistence change: accept the planned order ID as an idempotent proposal (same key/same payload returns the persisted original ID; same key/different payload conflicts) and persist quote/reservation references with the immutable priced line snapshot in the same durable boundary. Preserve the existing create API for non-checkout callers.

## Composition sequence

The host composition root should wire the ports and own transport/security configuration:

1. Resolve the trusted tenant and buyer from authenticated context.
2. Ask Pricing for one complete, immutable, time-bounded quote.
3. Validate exact line coverage and quote validity before requesting any reservation.
4. Resolve each commercial offering to Inventory item, warehouse, and UOM using authoritative mappings.
5. Reserve all seller orders with stable attempt-scoped idempotency keys.
6. Create or retrieve one Marketplace seller order per seller with the same planned order ID and durable quote/reservation references.
7. Persist the completed execution result through Marketplace's checkout-attempt lease boundary and versioned snapshot codec.
8. Reconcile ambiguous outcomes by stable idempotency key; do not compensate based solely on a timeout.

Payment capture, settlement, seller payout, refunds, and accounting remain Finance-owned and are deliberately outside this checkout slice.

## Required conformance evidence

The reusable `numou-marketplace-contract-tests` suites are necessary but not sufficient. Each concrete adapter must also demonstrate:

- tenant isolation at both application and persistence boundaries;
- same-key/same-request replay and same-key/different-request conflict;
- atomic persistence of idempotency claim and authoritative result;
- concurrency behavior under competing requests;
- rollback behavior when a transaction fails;
- reservation expiry, release, and command-key reconciliation;
- recovery after process failure between downstream success and Marketplace result persistence;
- quote expiry and exact priced-line identity validation.

Run the adapter suites against the real persistence adapter (prefer PostgreSQL/Testcontainers) and report the exact command and result. Until those tests run, mark the integration as contract-defined or in progress, not production-ready.

## Implementation ownership / next changes

1. **Commerce Pricing:** add the durable, tenant/buyer-scoped multi-line quote use case while preserving the existing price-resolution query.
2. **Supply Chain Inventory:** expose/confirm a stable public application facade for reservation reserve, lookup-by-command-key, release, and expiry; add offering-to-item/warehouse resolution only in the host integration layer.
3. **Marketplace:** align seller-order creation with the planned deterministic order ID and persist quote/reservation references atomically.
4. **Host composition:** implement the three Marketplace ports and run the reusable contract suites plus owner-specific PostgreSQL recovery tests.

These are separate owner-scoped changes. Do not combine them by importing one capability's internal packages into another repository.
