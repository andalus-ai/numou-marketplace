CREATE TABLE marketplace_storefront (
    id UUID PRIMARY KEY,
    tenant_id VARCHAR(160) NOT NULL,
    seller_party_id VARCHAR(160) NOT NULL,
    slug VARCHAR(120) NOT NULL,
    display_name VARCHAR(240) NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    logo_document_id VARCHAR(200),
    status VARCHAR(24) NOT NULL CHECK (status IN ('DRAFT','ACTIVE','SUSPENDED','ARCHIVED')),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_marketplace_storefront_tenant_slug UNIQUE (tenant_id, slug),
    CONSTRAINT uq_marketplace_storefront_tenant_seller UNIQUE (tenant_id, seller_party_id),
    CONSTRAINT ck_marketplace_storefront_time CHECK (updated_at >= created_at)
);
CREATE INDEX ix_marketplace_storefront_public ON marketplace_storefront (tenant_id, status, slug);

CREATE TABLE marketplace_listing (
    id UUID PRIMARY KEY,
    tenant_id VARCHAR(160) NOT NULL,
    seller_party_id VARCHAR(160) NOT NULL,
    offering_id VARCHAR(200) NOT NULL,
    price_book_id VARCHAR(200) NOT NULL,
    title VARCHAR(300) NOT NULL,
    description TEXT NOT NULL,
    status VARCHAR(24) NOT NULL CHECK (status IN ('DRAFT','PUBLISHED','PAUSED','ARCHIVED')),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT ck_marketplace_listing_time CHECK (updated_at >= created_at)
);
CREATE INDEX ix_marketplace_listing_tenant_seller ON marketplace_listing (tenant_id, seller_party_id);
CREATE INDEX ix_marketplace_listing_public ON marketplace_listing (tenant_id, status, updated_at DESC);
CREATE INDEX ix_marketplace_listing_offering ON marketplace_listing (tenant_id, offering_id);

-- Search projection is intentionally denormalized and non-authoritative.
CREATE TABLE marketplace_listing_search (
    tenant_id VARCHAR(160) NOT NULL,
    listing_id UUID NOT NULL,
    seller_party_id VARCHAR(160) NOT NULL,
    title VARCHAR(300) NOT NULL,
    summary TEXT NOT NULL DEFAULT '',
    category_id VARCHAR(160),
    tags TEXT[] NOT NULL DEFAULT '{}',
    storefront_slug VARCHAR(120),
    published_at TIMESTAMPTZ NOT NULL,
    search_document TSVECTOR GENERATED ALWAYS AS
      (to_tsvector('simple', coalesce(title,'') || ' ' || coalesce(summary,''))) STORED,
    PRIMARY KEY (tenant_id, listing_id),
    CONSTRAINT fk_marketplace_search_listing FOREIGN KEY (listing_id) REFERENCES marketplace_listing(id) ON DELETE CASCADE
);
CREATE INDEX ix_marketplace_search_tenant_published ON marketplace_listing_search (tenant_id, published_at DESC);
CREATE INDEX ix_marketplace_search_category ON marketplace_listing_search (tenant_id, category_id);
CREATE INDEX ix_marketplace_search_fts ON marketplace_listing_search USING GIN (search_document);

-- Same-transaction publication events; consumers track their own delivery position.
CREATE TABLE marketplace_outbox (
    event_id UUID PRIMARY KEY,
    tenant_id VARCHAR(160) NOT NULL,
    aggregate_type VARCHAR(80) NOT NULL,
    aggregate_id VARCHAR(200) NOT NULL,
    event_type VARCHAR(160) NOT NULL,
    payload JSONB NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    published_at TIMESTAMPTZ,
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0)
);
CREATE INDEX ix_marketplace_outbox_pending ON marketplace_outbox (occurred_at, event_id) WHERE published_at IS NULL;
