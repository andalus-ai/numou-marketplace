ALTER TABLE marketplace_checkout_attempt
    ADD CONSTRAINT uq_marketplace_checkout_attempt_scope UNIQUE (tenant_id, id, cart_id);

CREATE TABLE marketplace_checkout_seller_progress (
    id UUID PRIMARY KEY,
    tenant_id VARCHAR(160) NOT NULL,
    checkout_attempt_id UUID NOT NULL,
    
    cart_id UUID NOT NULL,
    seller_order_id UUID NOT NULL,
    seller_party_id VARCHAR(160) NOT NULL,
    pricing_quote_id VARCHAR(200) NOT NULL,
    inventory_reservation_id VARCHAR(200),
    status VARCHAR(32) NOT NULL CHECK (status IN ('QUOTED', 'RESERVED', 'ORDER_CREATED')),
    version BIGINT NOT NULL CHECK (version >= 0),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_marketplace_checkout_seller_progress
        UNIQUE (tenant_id, checkout_attempt_id, seller_order_id),
    CONSTRAINT fk_marketplace_checkout_seller_progress_attempt
        FOREIGN KEY (tenant_id, checkout_attempt_id, cart_id)
        REFERENCES marketplace_checkout_attempt (tenant_id, id, cart_id) ON DELETE CASCADE,
    CONSTRAINT ck_marketplace_checkout_seller_progress_refs CHECK (
        (status = 'QUOTED' AND inventory_reservation_id IS NULL)
        OR
        (status IN ('RESERVED', 'ORDER_CREATED')
         AND inventory_reservation_id IS NOT NULL
         AND length(trim(inventory_reservation_id)) > 0)
    ),
    CONSTRAINT ck_marketplace_checkout_seller_progress_time CHECK (updated_at >= created_at)
);

CREATE INDEX ix_marketplace_checkout_seller_progress_recovery
    ON marketplace_checkout_seller_progress (tenant_id, checkout_attempt_id, status, seller_order_id);
