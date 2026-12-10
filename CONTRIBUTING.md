# Contributing to Oozly Search (`Oozly-Search`)

Welcome to Oozly Search. Because we are building a distributed web search engine from first principles, engineering discipline and incremental verification are mandatory.

---

## 1. Non-Negotiable Engineering Rules

All contributors must adhere to the following rules:

1. **No Search Engine Shortcuts**: Never introduce Elasticsearch, OpenSearch, or Solr as a primary or fallback search backend.
2. **Framework-Free Core Libraries**: `crawler-core` and `oozly-core` must remain pure Java 21 with zero Spring Boot, Kafka, JDBC, or HTTP framework dependencies.
3. **Clean Architecture**: Keep domain rules separated from infrastructure adapters via explicit ports.
4. **Event-Driven & Idempotent**: Distributed state transitions flow over Kafka with Transactional Outbox publishing, `inbox_processed_events` deduplication, and monotonic epochs/CAS checks.
5. **Crash-Safe by Design**: All critical workflows must account for retries, worker leases and heartbeats, partial uploads, and dead-letter routing.
6. **Database Migrations Only**: Never use JPA auto-DDL (`ddl-auto=update`); all PostgreSQL schema changes require forward-only versioned migrations (Flyway).
7. **Evidence-Based Performance Claims**: Never state throughput or latency figures unless a benchmark was actually executed on the current code and its test conditions are reported.
8. **Simplicity Over Speculation**: Avoid premature optimization and speculative abstractions; optimize only when profiling or benchmarks prove a bottleneck.

---

## 2. Mandatory Feature Development Workflow

Before writing implementation code for any task or pull request, follow this exact sequence:

1. **Inspect Existing Code**: Read the relevant module and neighboring code before modifying anything; never overwrite working code without understanding its invariants.
2. **Read Architecture & ADRs**: Review `docs/architecture/` and `docs/adr/` to ensure your design respects service boundaries, schemas, and security controls.
3. **Identify Dependencies**: Map upstream/downstream services, Kafka topics, MinIO buckets, Redis keys, and schema migrations impacted.
4. **Write an Implementation Plan**: Outline the small, reversible increments before coding (e.g., under `docs/plans/`).
5. **Identify Failure Scenarios**: Explicitly list crash points, duplicate events, network timeouts, malformed inputs, and security edge cases (especially SSRF/DNS rebinding and XSS).
6. **Define Test Cases**: Plan JUnit 5 unit tests and Testcontainers integration tests upfront.
7. **Implement in Small Increments**: Keep PRs focused on one vertical or module increment.
8. **Run Tests & Checks**: Execute all relevant unit, integration, and migration tests after your final edit.
9. **Report Accurately**: List exact modified files and exact observed test outputs (including scope and any skipped/filtered tests).

---

## 3. Branching and Documentation Conventions

- **Active Development Branch**: Work against feature branches cut from `dev` (or per repository maintainers' branch workflow) and submit focused PRs.
- **Architecture Decision Records (ADRs)**: Any decision introducing a new infrastructure dependency, changing on-disk segment binary formats, altering shard routing, or revising consistency semantics requires a new numbered file in `docs/adr/ADR-NNN-<slug>.md` before implementation merges.
- **Mermaid Diagrams**: Update diagrams in `docs/architecture/` whenever service boundaries or topic topologies change.

---

## 4. Testing Standards

| Test Tier | Tooling | Scope & Rules |
| :--- | :--- | :--- |
| **Unit Tests** | JUnit 5 (no Spring context) | URL normalization, `robots.txt`, SSRF/DNS checks, redirects, retry/backoff, HTML link extraction, VarInt/delta postings, skip pointers, BM25 math, query parser |
| **Integration Tests** | JUnit 5 + Testcontainers | Flyway migrations, PostgreSQL frontier leases/heartbeats/outbox/inbox, Kafka consumer idempotency/DLQ, MinIO segment upload/hydration, Redis robots cache & host concurrency |
| **Frontend Tests** | TypeScript strict check + Next.js tests | Safe HTML escaping, offset-based highlighting, `http/https` link validation |
| **Performance Tests** | JMH + Corpus Load Harness (`benchmarks/`) | Executed explicitly against documented hardware/corpus configuration; never extrapolated or fabricated |

---

## 5. Security Checklist for Reviewers

- [ ] Does `fetcher-worker` validate resolved IPs against private/loopback/link-local/metadata ranges before connecting (IP pinning) and across every redirect hop?
- [ ] Does `fetcher-worker` enforce bounded response sizes, strict timeouts, and static HTML parsing without executing JavaScript?
- [ ] Are crawled titles, URLs, and snippets rendered as plain text (never `dangerouslySetInnerHTML`) with `http/https` scheme checks?
- [ ] Are admin endpoints isolated from public query routes and authenticated?
- [ ] Are secrets excluded from Git, logs, and container images (only `.env.example` committed)?
- [ ] Do segment readers verify SHA-256 checksums before swapping active snapshots?
