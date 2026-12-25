ALTER TABLE marketplace_checkout_attempt
    ADD COLUMN lease_owner VARCHAR(200),
    ADD COLUMN lease_token UUID,
    ADD COLUMN lease_until TIMESTAMPTZ,
    ADD COLUMN lease_attempt_count INTEGER NOT NULL DEFAULT 0
        CHECK (lease_attempt_count >= 0);

ALTER TABLE marketplace_checkout_attempt
    ADD CONSTRAINT ck_marketplace_checkout_lease_fields CHECK (
        (lease_owner IS NULL AND lease_token IS NULL AND lease_until IS NULL)
        OR (lease_owner IS NOT NULL AND lease_token IS NOT NULL AND lease_until IS NOT NULL)
    );

CREATE INDEX ix_marketplace_checkout_lease_recovery
    ON marketplace_checkout_attempt (lease_until, updated_at)
    WHERE status IN ('STARTED', 'ORDERS_CREATED');
