CREATE TABLE marketplace_cart (
    id UUID PRIMARY KEY,
    tenant_id VARCHAR(200) NOT NULL,
    buyer_id VARCHAR(200) NOT NULL,
    status VARCHAR(32) NOT NULL CHECK (status IN (
        'ACTIVE', 'CHECKOUT_PENDING', 'CHECKED_OUT', 'ABANDONED'
    )),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_marketplace_cart_tenant_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_marketplace_cart_tenant_buyer_id UNIQUE (tenant_id, buyer_id, id),
    CONSTRAINT ck_marketplace_cart_time CHECK (updated_at >= created_at)
);

CREATE INDEX ix_marketplace_cart_tenant_buyer_updated
    ON marketplace_cart (tenant_id, buyer_id, updated_at DESC);

CREATE TABLE marketplace_cart_line (
    tenant_id VARCHAR(200) NOT NULL,
    buyer_id VARCHAR(200) NOT NULL,
    cart_id UUID NOT NULL,
    line_index INTEGER NOT NULL CHECK (line_index >= 0),
    listing_id UUID NOT NULL,
    offering_id VARCHAR(200) NOT NULL,
    seller_party_id VARCHAR(200) NOT NULL,
    price_quote_id VARCHAR(200) NOT NULL,
    quantity INTEGER NOT NULL CHECK (quantity > 0),
    configuration_ref VARCHAR(200),
    PRIMARY KEY (tenant_id, cart_id, line_index),
    CONSTRAINT uq_marketplace_cart_line_listing UNIQUE (tenant_id, cart_id, listing_id),
    CONSTRAINT fk_marketplace_cart_line_cart
        FOREIGN KEY (tenant_id, buyer_id, cart_id)
        REFERENCES marketplace_cart (tenant_id, buyer_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_marketplace_cart_line_configuration_ref
        CHECK (configuration_ref IS NULL OR length(trim(configuration_ref)) > 0)
);

CREATE INDEX ix_marketplace_cart_line_tenant_seller
    ON marketplace_cart_line (tenant_id, seller_party_id, cart_id);
