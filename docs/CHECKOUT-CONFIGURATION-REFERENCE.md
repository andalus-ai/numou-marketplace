# Checkout configuration reference

## Ownership

The Commerce Configuration capability owns product specifications, option groups, selected options, validation, and configuration lifecycle. Marketplace must not copy those aggregates or option-selection rules into its own domain.

Marketplace carries only an opaque `configurationRef`:

- on `MarketplaceCartLine`, so the buyer's selected configuration is retained with the line;
- in the immutable `CheckoutPlan` snapshot, so retries use the same selection;
- in the Pricing line request and response, so Pricing can resolve and validate the exact configuration it priced;
- on the resulting `MarketplaceOrderLine`, so the seller/fulfillment workflow can retrieve the same configuration later.

A configuration change is not a quantity update. `MarketplaceCart.addLine` rejects a different configuration for an existing listing; the caller must explicitly replace the line with a refreshed quote and configuration reference. Quantity changes preserve the existing reference.

The configuration reference is bounded, opaque, and optional for simple/non-configurable offerings. Marketplace stores no option codes, specification objects, or copied configuration JSON.

The current Marketplace repository contains the cart domain model but no cart persistence adapter. A host that persists carts must round-trip `configurationRef` when saving and rehydrating cart lines. Once checkout starts, the durable checkout-plan snapshot is the recovery source of truth.

## Required host validation

A non-null reference is not proof of validity by itself. Before Pricing resolves a configured line, the host adapter must:

1. Resolve the reference through the owning Configuration capability using trusted tenant context.
2. Verify that the configuration is completed and immutable.
3. Verify that its product matches the canonical product behind the selected offering.
4. Verify that the configuration is authorized for the buyer/tenant and is valid for this offering/channel.
5. Pass the exact resolved configuration to Pricing; never construct an empty/default configuration as a fallback for a missing configured reference.
6. Ensure Pricing's returned quote line carries the same reference, and Marketplace verifies that correlation before Inventory reservation or seller-order creation.

If the offering requires configuration and the reference is absent, reject checkout. If the reference is present but cannot be resolved or validated, fail closed.

## Current upstream limitation

The current Configuration API exposes `ProductConfigurationRepository.findById` and the domain prevents mutation after completion. However, the public repository contract currently does not express tenant-scoped lookup, and the inspected repository implementation is in-memory. A durable, tenant-aware Configuration retrieval contract and persistence adapter are therefore still required before configured-offering checkout can be enabled in production.

This Marketplace change is a data-preservation boundary only. It does not claim that configuration lookup, tenant authorization, or durable Configuration persistence has been implemented by Marketplace.

## Persistence and compatibility

- Existing simple cart/order line constructors remain source-compatible and produce a null configuration reference.
- The order-line schema adds a nullable `configuration_ref`; existing orders remain unchanged.
- The order idempotency fingerprint includes the reference only when non-null, preserving the previous fingerprint for existing simple lines.
- Checkout snapshot codecs must serialize the reference as part of the versioned plan and result schemas. Old snapshots without the field decode as null.
