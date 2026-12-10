CREATE SCHEMA IF NOT EXISTS indexer;

CREATE TABLE IF NOT EXISTS indexer.shard_indexed_docs (
    shard_id         INT          NOT NULL,
    doc_id           CHAR(64)     NOT NULL,
    content_sha256   CHAR(64)     NOT NULL,
    last_segment_id  VARCHAR(64),
    indexed_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    PRIMARY KEY (shard_id, doc_id)
);

CREATE TABLE IF NOT EXISTS indexer.outbox_events (
    id            UUID         PRIMARY KEY,
    topic         VARCHAR(128) NOT NULL,
    partition_key VARCHAR(128) NOT NULL,
    event_type    VARCHAR(128) NOT NULL,
    payload_json  JSONB        NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    published_at  TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_indexer_outbox_unpublished
    ON indexer.outbox_events (created_at ASC)
    WHERE published_at IS NULL;

CREATE TABLE IF NOT EXISTS indexer.inbox_processed_events (
    consumer_group VARCHAR(128) NOT NULL,
    event_id       VARCHAR(128) NOT NULL,
    processed_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    PRIMARY KEY (consumer_group, event_id)
);
