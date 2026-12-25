ALTER TABLE marketplace_outbox
    ADD COLUMN lease_token UUID,
    ADD COLUMN lease_until TIMESTAMPTZ,
    ADD COLUMN next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    ADD COLUMN last_error TEXT;

CREATE INDEX ix_marketplace_outbox_ready
    ON marketplace_outbox (next_attempt_at, occurred_at, event_id)
    WHERE published_at IS NULL;

CREATE INDEX ix_marketplace_outbox_expired_lease
    ON marketplace_outbox (lease_until)
    WHERE published_at IS NULL AND lease_token IS NOT NULL;
