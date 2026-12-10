# Oozly Search — Document Processing Engine Implementation Plan

> **Phase:** Phase 1B (Document Processing Pipeline)
> **Input:** `PageFetchedEvent` (`doc.page.fetched`)
> **Output:** `DocumentProcessedEvent` (`doc.processed`)
> **Out of Scope:** Inverted indexing (`oozly-core`, `indexer-worker`), BM25 ranking, and search query serving (`search-shard-node`, `query-gateway`).

---

## 1. Module & Dependency Design

```mermaid
flowchart LR
    Contracts["oozly-contracts (PageFetchedEvent, DocumentProcessedEvent)"]
    DocCore["document-processor-core (Pure Java 21 + Jsoup + Jackson JSON-LD)"]
    DocSvc["services/document-processor (Spring Boot + Postgres + Flyway + Kafka + MinIO)"]
    MinIO["MinIO / S3 (oozly-raw gzipped HTML)"]
    PG["PostgreSQL (docproc schema)"]
    Kafka["Apache Kafka (doc.page.fetched -> doc.processed)"]

    DocCore --> Contracts
    DocSvc --> Contracts
    DocSvc --> DocCore
    Kafka --> DocSvc
    DocSvc --> MinIO
    DocSvc --> PG
    DocSvc -->|Outbox Relay| Kafka
```

### Key Boundaries

- **`document-processor-core`** has **zero Spring Boot, Kafka, JDBC, or MinIO SDK dependencies**. It converts raw HTML + fetch context (`finalUrl`, `httpStatus`, `fetchedAt`, `redirectChain`) into a structured `ExtractedDocument` containing separate `title`, `metaDescription`, `headings`, `mainContent`, `language`, `publishedAt`, `outgoingLinks`, `structuredMetadata`, `contentSha256`, and `simHash64`.
- **`services/document-processor`** handles Kafka idempotency, raw HTML persistence in MinIO (`oozly-raw`), PostgreSQL `docproc` metadata & 4-band SimHash candidate matching, and Transactional Outbox emission of `DocumentProcessedEvent`.

---

## 2. Extraction Pipeline Architecture & Versioning

- **Pipeline Version (`EXTRACTION_PIPELINE_VERSION = "1.0.0"`)**:
  - Every `DocumentProcessedEvent` and every `docproc.document_metadata` row records `pipeline_version`.
  - If the same `(doc_id, raw_sha256, pipeline_version)` has already been committed, duplicate Kafka deliveries are idempotently ignored.
  - When `pipeline_version` is bumped (e.g., improved boilerplate heuristics or language detection), replaying `PageFetchedEvent` or re-reading `oozly-raw` cleanly reprocesses stale rows.

### Extraction Stages

1. **Safe HTML Parsing (`Jsoup`)**: Static DOM parsing (`Parser.htmlParser()`) with base URI resolution; zero script execution.
2. **Unicode Normalization (`UnicodeNormalizer`)**: NFC normalization (`Normalizer.Form.NFC`), removal of control characters (`\p{Cc}` excluding `\n`/`\t`), and whitespace normalization.
3. **Structured Metadata & Canonical Extraction**:
   - Canonical URL: `<link rel="canonical">` validated to `http/https` and normalized via `UrlNormalizer`; falls back to normalized `finalUrl`.
   - Title: `<title>` fallback `og:title` fallback first `<h1>`.
   - Meta description: `meta[name=description]` fallback `og:description`.
   - Publication date: `article:published_time`, `meta[name=pubdate|publishdate|date]`, `<time datetime>`, and JSON-LD `datePublished`.
   - Structured metadata map: `og:*`, `twitter:*`, `author`, `keywords`, and safe Jackson-parsed `<script type="application/ld+json">` objects.
4. **Outgoing Links & Anchor Text**:
   - Collected from static DOM `<a href>` elements (excluding `<script>`/`<style>`), resolved against `<base>` / `finalUrl`, normalized to `http/https` URLs, pairing `targetUrl`, Unicode-normalized `anchorText`, and `rel` attributes.
5. **Boilerplate & Navigation Removal**:
   - Clones document body and strips `<script>`, `<style>`, `<noscript>`, `<template>`, `<svg>`, `<iframe>`, `<nav>`, `<header>`, `<footer>`, `<aside>`, ARIA landmark roles (`navigation`, `banner`, `contentinfo`), and common boilerplate class/id patterns (`cookie`, `breadcrumb`, `sidebar`, `share-buttons`, `newsletter`).
   - Prefers `<main>` or `<article>` when non-empty; falls back safely to pruned `<body>` so legitimate minimal pages are not emptied.
6. **Field Separation & Hashing**:
   - `title`, `headings` (`List<HeadingSection(level, text)>`), and `mainContent` remain strictly separate fields.
   - `contentSha256 = SHA-256(title + "\n" + joinedHeadings + "\n" + mainContent)`.
7. **Near-Duplicate Fingerprinting Strategy (64-Bit SimHash + 4-Band Pigeonhole Index)**:
   - Tokenizes normalized `title + " " + mainContent` into Unicode alphanumeric lowercase tokens.
   - Builds overlapping 3-token shingles (falling back to unigrams for short texts; documents below 12 tokens are marked ineligible for fuzzy near-dup matching to avoid false positives on empty/stub pages).
   - Computes 64-bit FNV-1a token-shingle hash -> signed 64-element bit weight vector -> 64-bit `simHash64`.
   - **PostgreSQL 4-Band Indexing**: Splits `simHash64` into four 16-bit bands (`band0`, `band1`, `band2`, `band3`). By the Pigeonhole Principle, any two 64-bit hashes within Hamming distance `<= 3` must match identically in at least one 16-bit band. `document-processor` queries `WHERE (band0 = ? OR band1 = ? OR band2 = ? OR band3 = ?) AND doc_id <> ?` and computes exact `Long.bitCount(simHashA ^ simHashB) <= 3` in memory.

---

## 3. PostgreSQL Schema (`docproc` schema, Flyway `V1`)

1. `document_metadata`:
   - `doc_id` (PK, CHAR(64)), `canonical_url`, `final_url`, `pipeline_version`, `title`, `meta_description`, `headings_json` (JSONB), `language`, `published_at`, `content_sha256` (CHAR(64)), `raw_sha256` (CHAR(64)), `simhash64` (BIGINT), `band0..band3` (SMALLINT indexed), `near_duplicate_of_doc_id`, `near_duplicate_distance`, `raw_object_uri`, `structured_metadata_json` (JSONB), `outgoing_links_count`, `word_count`, `is_empty`, `fetched_at`, `processed_at`
2. `outbox_events`:
   - `id` (UUID PK), `aggregate_type`, `aggregate_id`, `topic`, `partition_key`, `event_type`, `payload_json` (JSONB), `created_at`, `published_at`
3. `inbox_processed_events`:
   - `(consumer_group, event_id)` PK, `processed_at`

---

## 4. Failure Scenarios & Test Cases

| Failure Scenario | Handling |
| :--- | :--- |
| Duplicate `PageFetchedEvent` on Kafka | `inbox_processed_events` skips duplicate `eventId`; matching `(doc_id, raw_sha256, pipeline_version)` also skips redundant reprocessing |
| Malformed / broken HTML or embedded `<script>` XSS | Jsoup repairs tag soup safely without executing scripts; boilerplate stripper removes `<script>`/`<style>`/`<iframe>` |
| Empty or whitespace-only HTML document | Marked `isEmpty = true`, `simHash64 = 0`, near-duplicate matching bypassed so empty documents never cluster together falsely |
| MinIO transient write failure | Retry with exponential backoff before Postgres TX commit; failed batches exceed retry cap and route to `doc.page.fetched.dlq` |
| Invalid JSON-LD block inside `<script type="application/ld+json">` | Safely ignored/logged without failing extraction of the rest of the page |

### Planned Test Fixtures & Suites

- `malformed.html` (broken tags, XSS payloads, HTML entities)
- `article-boilerplate.html` (nav/footer/sidebar stripping, `h1`-`h3`, `<time>`, OpenGraph, JSON-LD, links/anchors)
- `redirected-canonical.html` (redirect final URL vs `<link rel="canonical">`)
- `multilingual-hi.html`, `multilingual-ja.html`, `multilingual-es.html` (Unicode NFC, Devanagari, Japanese, Spanish accents)
- `near-dup-a.html` & `near-dup-b.html` (boilerplate variance with Hamming distance `<= 3`; distinct document verified Hamming distance `> 3`)
- `empty.html` & `whitespace-only.html`
- Testcontainers integration tests verifying MinIO raw HTML upload, PostgreSQL `docproc` Flyway schema + 4-band SimHash lookup, Kafka idempotency, and `DocumentProcessedEvent` emission.
