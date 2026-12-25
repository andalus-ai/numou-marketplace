CREATE TABLE marketplace_order (
    id UUID PRIMARY KEY,
    tenant_id VARCHAR(200) NOT NULL,
    buyer_id VARCHAR(200) NOT NULL,
    seller_id VARCHAR(200) NOT NULL,
    currency CHAR(3) NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    status VARCHAR(40) NOT NULL CHECK (status IN (
        'CREATED', 'SUBMITTED', 'SELLER_ACCEPTED', 'SELLER_REJECTED',
        'FULFILLMENT_REQUESTED', 'CANCELLED', 'COMPLETED'
    )),
    cancellation_reason VARCHAR(1000),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_marketplace_order_tenant_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_marketplace_order_tenant_seller UNIQUE (tenant_id, id, seller_id),
    CONSTRAINT ck_marketplace_order_cancel_reason CHECK (
        (status = 'CANCELLED' AND cancellation_reason IS NOT NULL)
        OR (status <> 'CANCELLED')
    ),
    CONSTRAINT ck_marketplace_order_time CHECK (updated_at >= created_at)
);

CREATE INDEX ix_marketplace_order_tenant_buyer_created
    ON marketplace_order (tenant_id, buyer_id, created_at DESC);
CREATE INDEX ix_marketplace_order_tenant_seller_created
    ON marketplace_order (tenant_id, seller_id, created_at DESC);

CREATE TABLE marketplace_order_line (
    tenant_id VARCHAR(200) NOT NULL,
    order_id UUID NOT NULL,
    line_index INTEGER NOT NULL CHECK (line_index >= 0),
    line_id VARCHAR(200) NOT NULL,
    product_id VARCHAR(200) NOT NULL,
    offering_id VARCHAR(200) NOT NULL,
    seller_id VARCHAR(200) NOT NULL,
    description TEXT NOT NULL,
    quantity NUMERIC(38, 18) NOT NULL CHECK (quantity > 0),
    unit VARCHAR(100) NOT NULL,
    unit_price NUMERIC(38, 18) NOT NULL CHECK (unit_price >= 0),
    currency CHAR(3) NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    PRIMARY KEY (tenant_id, order_id, line_index),
    CONSTRAINT uq_marketplace_order_line_id UNIQUE (tenant_id, order_id, line_id),
    CONSTRAINT fk_marketplace_order_line_order_seller
        FOREIGN KEY (tenant_id, order_id, seller_id)
        REFERENCES marketplace_order (tenant_id, id, seller_id) ON DELETE RESTRICT,
    CONSTRAINT ck_marketplace_order_line_currency CHECK (currency = upper(currency))
);
CREATE INDEX ix_marketplace_order_line_tenant_seller
    ON marketplace_order_line (tenant_id, seller_id, order_id);
