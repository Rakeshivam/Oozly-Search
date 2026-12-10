CREATE SCHEMA IF NOT EXISTS indexmgr;

CREATE TABLE IF NOT EXISTS indexmgr.shard_current_generation (
    shard_id           INT         PRIMARY KEY,
    current_generation BIGINT      NOT NULL DEFAULT 0,
    updated_at         TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

INSERT INTO indexmgr.shard_current_generation (shard_id, current_generation)
VALUES (0, 0), (1, 0), (2, 0)
ON CONFLICT (shard_id) DO NOTHING;

CREATE TABLE IF NOT EXISTS indexmgr.shard_manifests (
    shard_id          INT         NOT NULL,
    generation        BIGINT      NOT NULL,
    manifest_minio_key TEXT       NOT NULL,
    segments_json     JSONB       NOT NULL,
    total_live_docs   INT         NOT NULL,
    published_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (shard_id, generation)
);

CREATE TABLE IF NOT EXISTS indexmgr.replica_registry (
    replica_id        VARCHAR(128) PRIMARY KEY,
    shard_id          INT          NOT NULL,
    base_url          TEXT         NOT NULL,
    loaded_generation BIGINT       NOT NULL DEFAULT 0,
    status            VARCHAR(32)  NOT NULL,
    last_heartbeat_at TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    last_error        TEXT
);

CREATE INDEX IF NOT EXISTS idx_indexmgr_replica_shard
    ON indexmgr.replica_registry (shard_id, status);

CREATE TABLE IF NOT EXISTS indexmgr.reconciliation_log (
    id         UUID         PRIMARY KEY,
    shard_id   INT          NOT NULL,
    replica_id VARCHAR(128),
    action     VARCHAR(64)  NOT NULL,
    details    TEXT,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS indexmgr.outbox_events (
    id            UUID         PRIMARY KEY,
    topic         VARCHAR(128) NOT NULL,
    partition_key VARCHAR(128) NOT NULL,
    event_type    VARCHAR(128) NOT NULL,
    payload_json  JSONB        NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    published_at  TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_indexmgr_outbox_unpublished
    ON indexmgr.outbox_events (created_at ASC)
    WHERE published_at IS NULL;

CREATE TABLE IF NOT EXISTS indexmgr.inbox_processed_events (
    consumer_group VARCHAR(128) NOT NULL,
    event_id       VARCHAR(128) NOT NULL,
    processed_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    PRIMARY KEY (consumer_group, event_id)
);
