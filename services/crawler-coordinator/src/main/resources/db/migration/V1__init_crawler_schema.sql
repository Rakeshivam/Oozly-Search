CREATE SCHEMA IF NOT EXISTS crawler;

CREATE TABLE IF NOT EXISTS crawler.crawl_domains (
    domain          VARCHAR(255) PRIMARY KEY,
    status          VARCHAR(32)  NOT NULL DEFAULT 'ALLOWED',
    max_concurrency INT          NOT NULL DEFAULT 2,
    crawl_delay_ms  BIGINT       NOT NULL DEFAULT 500,
    pages_fetched   INT          NOT NULL DEFAULT 0,
    max_pages       INT          NOT NULL DEFAULT 500,
    next_allowed_at TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS crawler.crawl_frontier (
    url_hash          CHAR(64)     PRIMARY KEY,
    canonical_url     TEXT         NOT NULL UNIQUE,
    domain            VARCHAR(255) NOT NULL REFERENCES crawler.crawl_domains(domain),
    depth             INT          NOT NULL,
    priority          INT          NOT NULL DEFAULT 100,
    status            VARCHAR(32)  NOT NULL,
    lease_owner       VARCHAR(128),
    lease_token       VARCHAR(64),
    lease_expires_at  TIMESTAMPTZ,
    retry_count       INT          NOT NULL DEFAULT 0,
    next_fetch_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    last_etag         VARCHAR(255),
    last_modified     VARCHAR(255),
    last_content_hash CHAR(64),
    last_http_status  INT,
    last_error        TEXT,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_crawl_frontier_due
    ON crawler.crawl_frontier (domain, priority DESC, next_fetch_at ASC)
    WHERE status = 'PENDING';

CREATE INDEX IF NOT EXISTS idx_crawl_frontier_expired_leases
    ON crawler.crawl_frontier (lease_expires_at)
    WHERE status = 'LEASED';

CREATE TABLE IF NOT EXISTS crawler.outbox_events (
    id            UUID         PRIMARY KEY,
    topic         VARCHAR(128) NOT NULL,
    partition_key VARCHAR(128) NOT NULL,
    event_type    VARCHAR(128) NOT NULL,
    payload_json  JSONB        NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    published_at  TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_crawler_outbox_unpublished
    ON crawler.outbox_events (created_at ASC)
    WHERE published_at IS NULL;

CREATE TABLE IF NOT EXISTS crawler.inbox_processed_events (
    consumer_group VARCHAR(128) NOT NULL,
    event_id       VARCHAR(128) NOT NULL,
    processed_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    PRIMARY KEY (consumer_group, event_id)
);
