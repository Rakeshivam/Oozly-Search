# Oozly Search — Crawler Foundation Implementation Plan

> **Phase:** Phase 1 (Distributed Web Crawler Foundation)
> **Scope:** `oozly-contracts`, `crawler-core`, `crawler-coordinator`, `fetcher-worker`, `deploy/docker/docker-compose.yml`
> **Out of Scope:** Indexing (`oozly-core`, `indexer-worker`) and search query serving (`search-shard-node`, `query-gateway`) — explicitly deferred until the crawler foundation is verified.

---

## 1. Dependencies & Maven Module Graph

```mermaid
flowchart LR
    Parent["pom.xml (Java 21, Spring Boot 3.4.x BOM, JUnit 5, Testcontainers)"]
    Contracts["oozly-contracts (Pure Java 21)"]
    Core["crawler-core (Pure Java 21 + Jsoup + HttpClient5)"]
    Coord["services/crawler-coordinator (Spring Boot Web + JDBC + Flyway + Kafka + Postgres)"]
    Fetch["services/fetcher-worker (Spring Boot + Kafka + Redis + crawler-core)"]

    Core --> Contracts
    Coord --> Contracts
    Coord --> Core
    Fetch --> Contracts
    Fetch --> Core
    Parent -.-> Contracts
    Parent -.-> Core
    Parent -.-> Coord
    Parent -.-> Fetch
```

### External Infrastructure & Library Dependencies

| Module | Dependencies |
| :--- | :--- |
| `oozly-contracts` | JDK 21, Jackson annotations (data-binding contracts only, no Spring) |
| `crawler-core` | `oozly-contracts`, `org.jsoup:jsoup` (static HTML DOM only — zero JS execution), `org.apache.httpcomponents.client5:httpclient5` (for custom `DnsResolver` IP pinning & disabled auto-redirects; zero Spring) |
| `crawler-coordinator` | Spring Boot (`spring-boot-starter-web`, `spring-boot-starter-jdbc`, `spring-boot-starter-actuator`), `spring-kafka`, `flyway-core`, `flyway-database-postgresql`, `postgresql`, `micrometer-registry-prometheus` |
| `fetcher-worker` | Spring Boot (`spring-boot-starter`, `spring-boot-starter-data-redis`, `spring-boot-starter-actuator`), `spring-kafka`, `crawler-core`, `micrometer-registry-prometheus` |
| Local Docker Stack | PostgreSQL 16, Apache Kafka (KRaft), Redis 7, Prometheus, Grafana (plus optional permitted-site mock HTTP server for controlled E2E smoke tests) |

---

## 2. Responsibilities & Architecture Mapping

| Requirement | Responsible Component | Design Details |
| :--- | :--- | :--- |
| 1. URL normalization & canonicalization | `crawler-core` (`UrlNormalizer`) | Lowercase scheme/host, strip default ports (`:80`, `:443`), remove `#fragment`, resolve `./` and `../` path segments, sort query parameters, strip known tracking params (`utm_*`, `fbclid`, `gclid`), preserve root `/` trailing slash |
| 2. Seed URL ingestion | `crawler-coordinator` (`POST /api/v1/seeds`) | Validates scheme (`http/https`), permitted domain allowlist, normalizes URL, computes `docId`, inserts `crawl_frontier` (`depth=0`) idempotently |
| 3. Durable URL frontier | `crawler-coordinator` + PostgreSQL (`crawler` schema) | Flyway-managed `crawl_frontier` table with `status`, `priority`, `depth`, `next_fetch_at`, `lease_owner`, `lease_expires_at`, `retry_count`, `last_etag`, `last_modified` |
| 4. URL deduplication | `crawler-core` + `crawler-coordinator` | Primary key `url_hash = SHA-256(canonicalUrl)` (`ON CONFLICT DO NOTHING`); content-level `last_content_hash` tracked for unchanged recrawls |
| 5. Domain-based scheduling | `crawler-coordinator` + `fetcher-worker` | `crawl_domains` tracks `max_concurrency`, `active_leases`, `crawl_delay_ms`, `next_allowed_at`; coordinator claims at most `max_concurrency` eligible URLs per domain |
| 6. `robots.txt` compliance | `crawler-core` + `fetcher-worker` | `RobotsTxtParser` supports `User-Agent` (`OozlyBot` before `*`), `Allow`/`Disallow` longest-match, `*` and `$`, `Crawl-delay`; cached in Redis (`crawl:robots:{host}`) with explicit expiry TTL |
| 7. HTTP fetching | `crawler-core` + `fetcher-worker` | HttpClient5 with custom `DnsResolver`, explicit `User-Agent: OozlyBot/1.0 (+https://oozly.search/bot)`, connect/read/total timeouts, max response byte cap (e.g., 5 MB), MIME allowlist (`text/html`, `application/xhtml+xml`, `text/plain`) |
| 8. Redirect handling | `crawler-core` (`RedirectingFetchExecutor`) | Auto-redirects disabled; each `301/302/303/307/308` hop resolves relative `Location`, normalizes URL, checks permitted-domain/SSRF/robots policy, increments hop counter (`<= 5`), and detects redirect cycles |
| 9. Conditional requests | `crawler-coordinator` + `fetcher-worker` | Frontier persists `last_etag` and `last_modified`; scheduled event attaches them; fetcher sends `If-None-Match` / `If-Modified-Since`; `304 Not Modified` schedules next recrawl without emitting duplicate content |
| 10. Retry scheduling | `crawler-core` + `crawler-coordinator` | `RetryAfterParser` handles integer seconds and HTTP-date; exponential backoff with jitter on `5xx`/timeouts/`429`; permanent `4xx` (except `408`/`429`) marks `BLOCKED`; exhausted retries move URL to `FAILED` + `.dlq` |
| 11. Crawl depth & page limits | `crawler-coordinator` + `crawler-core` | Configured `maxDepth` and `maxPagesPerDomain` / `maxTotalPages`; discovered outlinks exceeding `maxDepth` or domain page quota are filtered before frontier insert |
| 12. Worker leases & heartbeat | `crawler-coordinator` + `fetcher-worker` | Coordinator sets `lease_owner`, `lease_token`, `lease_expires_at` (`NOW() + leaseDuration`); `fetcher-worker` sends periodic heartbeats (`POST /internal/leases/{leaseToken}/heartbeat`); reaper reclaims expired leases back to `PENDING` |
| 13. HTML link extraction | `crawler-core` (`HtmlLinkExtractor`) | Static Jsoup DOM extraction (`a[href]`, `title`, clean visible body text, meta description/canonical); **never executes JavaScript**; resolves relative links and filters non-HTTP schemes |
| 14. Structured `PageFetchedEvent` | `oozly-contracts` + `fetcher-worker` | Published to Kafka topic `doc.page.fetched` keyed by `shardId` (`ShardRouter.shardFor(docId)`) containing `eventId`, `docId`, `shardId`, `canonicalUrl`, `finalUrl`, `httpStatus`, `title`, `extractedText`, `contentHash`, `etag`, `lastModified`, `fetchedAt`, `discoveredLinksCount` |

---

## 3. PostgreSQL Schema Plan (`crawler` schema, Flyway `V1`)

1. `crawl_domains`:
   - `domain` (PK), `status` (`ALLOWED`, `PAUSED`, `BLOCKED`), `max_concurrency`, `crawl_delay_ms`, `pages_fetched`, `max_pages`, `next_allowed_at`, `created_at`, `updated_at`
2. `crawl_frontier`:
   - `url_hash` (PK, CHAR(64)), `canonical_url` (TEXT UNIQUE), `domain` (FK/indexed), `depth`, `priority`, `status` (`PENDING`, `LEASED`, `FETCHED`, `FAILED`, `BLOCKED`), `lease_owner`, `lease_token`, `lease_expires_at`, `retry_count`, `next_fetch_at`, `last_etag`, `last_modified`, `last_content_hash`, `last_http_status`, `last_error`, `created_at`, `updated_at`
3. `outbox_events`:
   - `id` (UUID PK), `aggregate_type`, `aggregate_id`, `topic`, `partition_key`, `event_type`, `payload_json` (JSONB), `created_at`, `published_at`
4. `inbox_processed_events`:
   - `(consumer_group, event_id)` PK, `processed_at`

---

## 4. Security Architecture Details (SSRF & Hostile HTML)

- **SSRF Validation (`SsrfAddressValidator`)**:
  - Rejects `localhost`, `*.localhost`, `127.0.0.0/8`, `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, `169.254.0.0/16` (AWS/GCP/Azure IMDS), `100.64.0.0/10` (CGNAT), `0.0.0.0/8`, multicast/reserved IPv4, IPv6 loopback (`::1`), link-local (`fe80::/10`), ULA (`fc00::/7`, including AWS IPv6 IMDS `fd00:ec2::254`), and **IPv4-mapped IPv6** (`::ffff:127.0.0.1`, `::ffff:169.254.169.254`).
- **DNS Rebinding Prevention**:
  - `PinningDnsResolver` resolves DNS once per hop, validates **every** returned `InetAddress` (rejecting if ANY returned A/AAAA record is non-public), and pins the validated address inside the HttpClient5 connection operator so no second lookup occurs at TCP connect time.
  - Controlled-environment tests may explicitly opt in a test flag (`allowLoopbackForLocalTest` disabled by default and never enabled in production profiles) or verify SSRF rejection against `127.0.0.1` / `169.254.169.254` while mocking the public target IP at the `DnsResolver` / transport test seam.

---

## 5. Failure Scenarios Matrix

| ID | Failure Scenario | Expected System Behavior |
| :--- | :--- | :--- |
| F1 | Worker crashes (`SIGKILL`) mid-fetch | Heartbeats stop; coordinator reaper detects `lease_expires_at < NOW()`, clears `lease_token`, increments retry/backoff or resets status to `PENDING` for re-dispatch |
| F2 | Stale worker wakes up after lease expired and submits outcome | Coordinator validates `lease_token` matches current active frontier lease; stale outcome is ignored cleanly |
| F3 | Duplicate Kafka `crawl.links.discovered` or `crawl.fetch.outcome` | `inbox_processed_events` skips duplicate `eventId`; `crawl_frontier` insert uses `ON CONFLICT (url_hash) DO NOTHING` |
| F4 | Redirect target points to `http://127.0.0.1` or `http://169.254.169.254/latest/meta-data` | Hop-by-hop `RedirectingFetchExecutor` validates redirect URL + resolved IPs before opening TCP socket, aborts immediately, marks `BLOCKED` |
| F5 | DNS rebinding (first lookup returns public IP, connect-time DNS tries private IP) | `PinningDnsResolver` binds the exact pre-validated `InetAddress` into the socket connect step; second lookup never occurs |
| F6 | Malicious `robots.txt` unavailable (`5xx` vs `404`) | `404` allows crawl with default politeness; `5xx` fails safe (defers crawl with backoff rather than ignoring robots); `401/403` treated per strict policy (disallow) |
| F7 | Oversized payload (100 MB stream or gzip bomb) | Streaming byte counter aborts download at configured `maxResponseBytes` before loading full payload into memory |
| F8 | Slow tarpit HTTP server | Connect + socket read + total fetch deadline cancels request and triggers bounded retry with exponential backoff |
| F9 | Redis unavailable temporarily | `fetcher-worker` falls back to in-memory per-host lock + `robots.txt` cache and logs degraded cache metric rather than crashing or flooding hosts |

---

## 6. Test Cases Plan (Mapping All 8 Required Suites)

1. **URL Normalization Tests (`crawler-core`)**:
   - Case folding on scheme/host, default port removal, fragment removal, dot-segment resolution, query parameter sorting & tracking-param stripping, percent-encoding normalization, invalid scheme rejection.
2. **Redirect Tests (`crawler-core`)**:
   - `301`/`302`/`307`/`308` relative & absolute `Location`, max hop enforcement (fails after limit), redirect loop detection (`A -> B -> A`), redirect to disallowed domain or SSRF target aborted.
3. **Robots Compliance Tests (`crawler-core` + `fetcher-worker`)**:
   - `OozlyBot` section precedence over `*`, longest `Allow`/`Disallow` rule precedence, wildcard `*` and `$` suffix rules, `Crawl-delay` parsing, `robots.txt` cache TTL expiry and refresh, `5xx` fail-closed deferral.
4. **SSRF Protection Tests (`crawler-core`)**:
   - Blocks `localhost`, `127.0.0.1`, `10.x`, `172.16.x`, `192.168.x`, `169.254.169.254`, `100.64.0.1`, `::1`, `fe80::1`, `fc00::1`, `fd00:ec2::254`, IPv4-mapped IPv6 `::ffff:127.0.0.1`, mixed public+private multi-A-record DNS response, and single-lookup IP pinning verification (DNS rebinding resistance).
5. **Duplicate URL Tests (`crawler-core` + `crawler-coordinator` Testcontainers)**:
   - Equivalent unnormalized URLs (`http://Example.com:80/a?b=2&a=1#frag` vs `http://example.com/a?a=1&b=2`) produce identical `urlHash`; concurrent seed/discovered-link inserts deduplicate cleanly in PostgreSQL.
6. **Retry Tests (`crawler-core` + `crawler-coordinator` + `fetcher-worker`)**:
   - `503` + `Retry-After` (seconds and RFC 1123 HTTP-date), `429`, socket timeout backoff scheduling, `304 Not Modified` conditional request handling, DLQ transition once max retries exceeded.
7. **Host Concurrency Tests (`crawler-coordinator` + `fetcher-worker`)**:
   - Concurrent workers attempting to fetch multiple URLs on the same host honor `maxConcurrency` and `Crawl-delay` / minimum host request interval without parallel violation.
8. **Worker Crash Recovery Tests (`crawler-coordinator` Testcontainers)**:
   - Lease acquired -> heartbeats extend `lease_expires_at` -> simulated worker crash stops heartbeats -> lease expires -> coordinator reaper reclaims URL back to `PENDING` -> healthy worker leases and completes crawl, rejecting stale outcome from dead worker.

---

## 7. Incremental Implementation Sequence

1. **Increment 1**: Root `pom.xml`, `oozly-contracts`, `crawler-core` (URL normalizer, SSRF validator, `robots.txt` parser, `Retry-After`, link extractor, unit tests). Run `mvn test -pl oozly-contracts,crawler-core`.
2. **Increment 2**: `crawler-core` HTTP fetch pipeline (`RedirectingFetchExecutor`, HttpClient5 `PinningDnsResolver`, redirect/SSRF/conditional/retry tests). Run `mvn test -pl crawler-core`.
3. **Increment 3**: `deploy/docker/docker-compose.yml` + `crawler-coordinator` (Flyway `V1` schema, seed API, domain-based frontier scheduler, leases/heartbeats/reaper, Outbox/Inbox, Testcontainers Postgres/Kafka tests). Run `mvn test -pl services/crawler-coordinator`.
4. **Increment 4**: `fetcher-worker` (Kafka consumer, Redis `robots.txt` cache & per-host concurrency limiter, heartbeat sender, `PageFetchedEvent` producer, Testcontainers + MockWebServer E2E crawl verification against controlled permitted websites). Run full `mvn verify`.
