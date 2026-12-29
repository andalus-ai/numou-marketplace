ALTER TABLE marketplace_order_line
    ADD COLUMN configuration_ref VARCHAR(200);

ALTER TABLE marketplace_order_line
    ADD CONSTRAINT ck_marketplace_order_line_configuration_ref
    CHECK (configuration_ref IS NULL OR length(trim(configuration_ref)) > 0);

CREATE INDEX ix_marketplace_order_line_tenant_configuration_ref
    ON marketplace_order_line (tenant_id, configuration_ref)
    WHERE configuration_ref IS NOT NULL;
