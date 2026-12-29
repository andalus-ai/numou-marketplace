ALTER TABLE marketplace_cart
    ADD COLUMN checkout_idempotency_key VARCHAR(200);

ALTER TABLE marketplace_cart
    ADD CONSTRAINT ck_marketplace_cart_checkout_idempotency_key
    CHECK (checkout_idempotency_key IS NULL OR length(trim(checkout_idempotency_key)) > 0);

CREATE UNIQUE INDEX uq_marketplace_cart_tenant_buyer_checkout_key
    ON marketplace_cart (tenant_id, buyer_id, checkout_idempotency_key)
    WHERE checkout_idempotency_key IS NOT NULL;
