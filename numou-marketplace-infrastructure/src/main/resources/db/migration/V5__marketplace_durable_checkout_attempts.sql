CREATE TABLE marketplace_checkout_attempt (
    id UUID PRIMARY KEY,
    tenant_id VARCHAR(160) NOT NULL,
    buyer_party_id VARCHAR(160) NOT NULL,
    cart_id UUID NOT NULL,
    idempotency_key VARCHAR(200) NOT NULL,
    checkout_plan JSONB NOT NULL,
    status VARCHAR(32) NOT NULL CHECK (status IN ('STARTED', 'ORDERS_CREATED', 'COMPLETED', 'FAILED')),
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
    result JSONB,
    failure_code VARCHAR(120),
    failure_message VARCHAR(2000),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_marketplace_checkout_tenant_cart UNIQUE (tenant_id, cart_id),
    CONSTRAINT uq_marketplace_checkout_idempotency UNIQUE (tenant_id, buyer_party_id, idempotency_key),
    CONSTRAINT ck_marketplace_checkout_time CHECK (updated_at >= created_at),
    CONSTRAINT ck_marketplace_checkout_terminal_data CHECK (
        (status = 'COMPLETED' AND result IS NOT NULL AND failure_code IS NULL)
        OR (status = 'FAILED' AND failure_code IS NOT NULL AND result IS NULL)
        OR (status IN ('STARTED', 'ORDERS_CREATED') AND result IS NULL AND failure_code IS NULL)
    )
);
CREATE INDEX ix_marketplace_checkout_recovery
    ON marketplace_checkout_attempt (tenant_id, status, updated_at)
    WHERE status IN ('STARTED', 'ORDERS_CREATED');
