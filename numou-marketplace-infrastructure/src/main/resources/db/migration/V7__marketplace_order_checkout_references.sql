ALTER TABLE marketplace_order
    ADD COLUMN pricing_quote_id VARCHAR(200),
    ADD COLUMN inventory_reservation_id VARCHAR(200);

ALTER TABLE marketplace_order
    ADD CONSTRAINT ck_marketplace_order_checkout_references
    CHECK (
        (pricing_quote_id IS NULL AND inventory_reservation_id IS NULL)
        OR
        (pricing_quote_id IS NOT NULL AND length(trim(pricing_quote_id)) > 0
         AND inventory_reservation_id IS NOT NULL AND length(trim(inventory_reservation_id)) > 0)
    );

CREATE INDEX ix_marketplace_order_tenant_pricing_quote
    ON marketplace_order (tenant_id, pricing_quote_id)
    WHERE pricing_quote_id IS NOT NULL;

CREATE INDEX ix_marketplace_order_tenant_inventory_reservation
    ON marketplace_order (tenant_id, inventory_reservation_id)
    WHERE inventory_reservation_id IS NOT NULL;
