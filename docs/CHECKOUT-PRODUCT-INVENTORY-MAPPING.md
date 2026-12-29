# Checkout product and inventory mapping

## Responsibility boundary

Marketplace owns listings, offerings, seller identity references, carts, and seller-scoped checkout coordination. It does not own canonical product identity, inventory item selection, warehouse selection, stock, or reservation lifecycle.

- Pricing returns authoritative product identity, unit, quantity, price, and currency for every validated checkout line.
- Inventory owns product-to-inventory-item links, item UOM, stock availability, reservation identity, idempotency, expiry, and release.
- Warehouse or the host composition selects an authorized fulfillment warehouse and the correct stocked item/variant.
- Marketplace passes canonical product identity and UOM as data; it must not guess an inventory item or warehouse.

## Reservation adapter contract

`CheckoutInventoryReservationPort.ReservationLine` carries:

- `productId`: canonical product identity returned by the validated Pricing quote.
- `offeringId`: commercial offering identity from the immutable checkout plan.
- `quantity`: requested checkout quantity.
- `unit`: canonical unit returned with the priced line.

Both legacy and durable checkout coordinator paths populate these fields from the validated Pricing line. The host adapter resolves the exact product reference, inventory item, and authorized warehouse using tenant-scoped Product/Inventory/Warehouse capabilities. It then calls Inventory's product-linked reservation facade with explicit item and warehouse IDs. Inventory verifies the item-to-product link and canonical item UOM; it does not infer variants or warehouses.

The reservation idempotency key must remain stable across checkout retries. The durable coordinator derives it from tenant, checkout attempt, seller-order, and operation using a versioned SHA-256 key. The adapter must return the authoritative reservation ID, state, and expiry. Do not release a reservation from Marketplace after an uncertain downstream failure; reconcile through Inventory's lifecycle.

## Pricing configuration boundary

The Marketplace cart line now carries an optional opaque `configurationRef`, owned by the Configuration capability. It is a reference to an immutable, completed configuration snapshot—not a mutable draft ID, a serialized copy of option data, or a Marketplace-owned configuration aggregate. Simple/non-configurable offerings may leave it null.

The reference is retained by cart quantity changes, seller-order plans, and the versioned checkout-plan snapshot. Replacing a selected configuration requires a refreshed source price quote; the cart rejects a configuration-reference change paired with the old quote. Durable checkout forwards the exact reference to Pricing and validates that the returned priced line carries the same reference before any Inventory or Order call.

The host Pricing adapter must resolve the reference within the trusted tenant and verify it belongs to the requested offering and canonical product, is completed/validated, and represents the exact selected options. It must bind the resolved configuration data into the durable quote request fingerprint and immutable quote snapshot. Do not synthesize configuration data, accept mutable references, or silently use a global price book. A missing, stale, cross-tenant, wrong-product, or wrong-offering reference must fail closed.

## Validation expectations

- Reject missing product identity, offering identity, unit, or non-positive quantity before invoking the host adapter.
- Resolve inventory item and warehouse explicitly for each line; never select the first matching item or a default warehouse without an authorized Warehouse policy.
- Verify returned reservation identity, state, and expiry before creating any seller order.
- Preserve same-key/same-payload replay and changed-payload conflict behavior in the Inventory adapter.
- Keep integration tests against real tenant-scoped adapters in the host composition; Marketplace contract tests alone do not prove adapter persistence or tenant isolation.
