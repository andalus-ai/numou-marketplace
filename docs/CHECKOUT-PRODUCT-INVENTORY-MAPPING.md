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

The Marketplace checkout pricing port remains neutral and must not import Commerce Pricing domain classes. Its host adapter is responsible for constructing a tenant-scoped Pricing request and resolving the completed, validated configuration context required by Pricing.

Do not synthesize a configuration or silently use a global price book. The current Marketplace cart line carries listing, offering, seller, source quote identity, and quantity; it does not yet persist a selected configuration snapshot. Therefore configurable-offering checkout must not be enabled through this adapter until the cart/checkout snapshot can carry a stable, validated configuration reference (including selected options) or an authoritative Commerce configuration lookup can recover that exact snapshot.

## Validation expectations

- Reject missing product identity, offering identity, unit, or non-positive quantity before invoking the host adapter.
- Resolve inventory item and warehouse explicitly for each line; never select the first matching item or a default warehouse without an authorized Warehouse policy.
- Verify returned reservation identity, state, and expiry before creating any seller order.
- Preserve same-key/same-payload replay and changed-payload conflict behavior in the Inventory adapter.
- Keep integration tests against real tenant-scoped adapters in the host composition; Marketplace contract tests alone do not prove adapter persistence or tenant isolation.
