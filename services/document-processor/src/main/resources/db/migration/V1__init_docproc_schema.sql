CREATE SCHEMA IF NOT EXISTS docproc;

CREATE TABLE IF NOT EXISTS docproc.document_metadata (
    doc_id                   CHAR(64)     PRIMARY KEY,
    canonical_url            TEXT         NOT NULL,
    final_url                TEXT         NOT NULL,
    pipeline_version         VARCHAR(32)  NOT NULL,
    title                    TEXT         NOT NULL,
    meta_description         TEXT         NOT NULL,
    headings_json            JSONB        NOT NULL,
    language                 VARCHAR(16)  NOT NULL,
    published_at             TIMESTAMPTZ,
    content_sha256           CHAR(64)     NOT NULL,
    raw_html_sha256          CHAR(64)     NOT NULL,
    simhash64                BIGINT       NOT NULL,
    band0                    SMALLINT     NOT NULL,
    band1                    SMALLINT     NOT NULL,
    band2                    SMALLINT     NOT NULL,
    band3                    SMALLINT     NOT NULL,
    near_duplicate_of_doc_id CHAR(64),
    near_duplicate_distance  INT,
    raw_object_uri           TEXT         NOT NULL,
    structured_metadata_json JSONB        NOT NULL,
    outgoing_links_count     INT          NOT NULL,
    word_count               INT          NOT NULL,
    is_empty                 BOOLEAN      NOT NULL,
    fetched_at               TIMESTAMPTZ  NOT NULL,
    processed_at             TIMESTAMPTZ  NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_docproc_band0 ON docproc.document_metadata (band0)
    WHERE is_empty = FALSE AND word_count >= 12;
CREATE INDEX IF NOT EXISTS idx_docproc_band1 ON docproc.document_metadata (band1)
    WHERE is_empty = FALSE AND word_count >= 12;
CREATE INDEX IF NOT EXISTS idx_docproc_band2 ON docproc.document_metadata (band2)
    WHERE is_empty = FALSE AND word_count >= 12;
CREATE INDEX IF NOT EXISTS idx_docproc_band3 ON docproc.document_metadata (band3)
    WHERE is_empty = FALSE AND word_count >= 12;
CREATE INDEX IF NOT EXISTS idx_docproc_content_sha256 ON docproc.document_metadata (content_sha256);

CREATE TABLE IF NOT EXISTS docproc.outbox_events (
    id            UUID         PRIMARY KEY,
    topic         VARCHAR(128) NOT NULL,
    partition_key VARCHAR(128) NOT NULL,
    event_type    VARCHAR(128) NOT NULL,
    payload_json  JSONB        NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    published_at  TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_docproc_outbox_unpublished
    ON docproc.outbox_events (created_at ASC)
    WHERE published_at IS NULL;

CREATE TABLE IF NOT EXISTS docproc.inbox_processed_events (
    consumer_group VARCHAR(128) NOT NULL,
    event_id       VARCHAR(128) NOT NULL,
    processed_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    PRIMARY KEY (consumer_group, event_id)
);
