-- Subscriber-side idempotency receipts. The consumer and event pair is globally unique;
-- tenant/event metadata is retained for audit and operational diagnosis.
CREATE TABLE marketplace_inbox (
    consumer_name VARCHAR(160) NOT NULL,
    event_id UUID NOT NULL,
    tenant_id VARCHAR(160) NOT NULL,
    event_type VARCHAR(200) NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (consumer_name, event_id)
);
CREATE INDEX ix_marketplace_inbox_tenant_processed
    ON marketplace_inbox (tenant_id, processed_at DESC);
