# Oozly Search Security Model

Because Oozly Search actively fetches, parses, indexes, and renders untrusted third-party web pages while exposing public query endpoints and administrative controls, security boundaries are designed on **zero trust of external web content** and **strict network/storage isolation**.

---

## 1. Threat Surface and Trust Zones

```mermaid
flowchart LR
    Internet["Untrusted External Web Sites"] -->|Outbound HTTP/HTTPS| FetchZone["Zone A: Fetcher Workers (DMZ Egress)"]
    EndUser["Public Search Users"] -->|HTTPS| EdgeZone["Zone B: Web UI and Query Gateway"]
    Operator["Authorized Operators"] -->|Authenticated HTTPS + RBAC| EdgeZone

    FetchZone -->|Kafka PageFetchedEvent and MinIO Write-Only| DataZone["Zone C: Internal Core (Kafka, Coordinator, Indexer, Search Nodes, Postgres, MinIO)"]
    EdgeZone -->|Internal Search RPC| DataZone
```

### Trust Assumptions

1. **External Web Servers and HTML Payloads Are Hostile**: Crawled responses may attempt Server-Side Request Forgery (SSRF), DNS rebinding, zip/decompression bombs, parser DoS, malicious redirects, script execution payloads, or XSS strings embedded in titles and snippets.
2. **Public Search Traffic Is Untrusted**: Query inputs may attempt query-parser DoS (excessive boolean clauses, wildcard/regex abuse if added later), deep-paging resource exhaustion, or scraping floods.
3. **Internal Service-to-Service Traffic Requires Least Privilege**: Compromising `fetcher-worker` must not allow reading `crawler` or `indexer` PostgreSQL databases, modifying `oozly-index` segments, or reaching Kubernetes cluster metadata APIs.

---

## 2. Crawler Security Controls (SSRF, DNS Rebinding, Parser Safety)

### 2.1 SSRF and DNS Rebinding Prevention

`crawler-core` and `fetcher-worker` enforce all of the following before opening any TCP socket:

- **Scheme Allowlist**: Accept only `http` and `https`. Reject `file`, `ftp`, `gopher`, `data`, `jar`, or custom schemes.
- **Pre-Connect DNS Resolution + IP Pinning**:
  1. Resolve DNS explicitly via a custom `DnsResolver` inside the HTTP transport.
  2. Reject any resolved IPv4 or IPv6 address falling into:
     - Loopback (`127.0.0.0/8`, `::1/128`)
     - Private networks (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, `fc00::/7` ULA)
     - Link-local / Cloud Instance Metadata (`169.254.0.0/16`, `fe80::/10`, `fd00:ec2::254`, hostnames `metadata.google.internal`, `localhost`, etc.)
     - Carrier-grade NAT (`100.64.0.0/10`), multicast, unspecified (`0.0.0.0/8`, `::/128`), documentation/reserved blocks, and **IPv4-mapped IPv6 addresses** (`::ffff:127.0.0.1`, `::ffff:169.254.169.254`, `::ffff:10.0.0.1`).
  3. Pin the validated `InetAddress` directly at TCP connect time so the HTTP client never performs a second unvalidated DNS resolution (prevents TOCTOU DNS rebinding).
- **Redirect Revalidation**: Disable automatic blind redirects in the HTTP client. Re-validate every `3xx` target URL through scheme canonicalization, domain/crawl scope rules, `robots.txt`, and SSRF DNS/IP validation, with a hard hop limit (e.g., max 5 redirects).
- **Kubernetes Egress NetworkPolicy**: At the infrastructure layer, restrict `fetcher-worker` egress so it can only reach Kafka, `crawler-coordinator` heartbeat API, MinIO (`oozly-raw`), Redis, and public external TCP ports 80/443 (explicitly denying private RFC1918 CIDRs, Kubernetes API CIDR, and `169.254.169.254/32`).

### 2.2 Resource Exhaustion and Static-Only Parsing

- **Strict Timeouts**: Connect timeout (e.g., 3 s), TLS handshake timeout (3 s), socket read timeout (5 s), and overall request deadline (15 s).
- **Payload & Compression Caps**: Cap maximum compressed and decompressed response body (e.g., 5-10 MB) with streaming byte counters to block decompression bombs.
- **Never Execute JavaScript**: `fetcher-worker` uses static HTML DOM parsing (`Jsoup`) purely to extract visible text, title, metadata, and anchor links. No headless browser or JS runtime is ever invoked on crawled pages.
- **MIME Allowlist**: Parse only `text/html`, `application/xhtml+xml`, and `text/plain`; discard binary downloads immediately after inspecting `Content-Type`.
- **Politeness and Identity**: Always declare an honest `User-Agent` (`OozlyBot/1.0 (+https://oozly.search/bot)`) and respect `robots.txt` `Disallow`, `Crawl-delay`, and HTTP `Retry-After`.

---

## 3. Query API, Input Validation, and UI XSS Controls

### 3.1 Query Gateway Protections

- **Query Bounds**:
  - Max query string length (e.g., 256 characters)
  - Max parsed AST terms/clauses (e.g., 16 terms / 4 nested clauses)
  - Max pagination window (`offset + limit <= 1,000`)
- **Rate Limiting**: Per-IP / per-API-key token bucket in Redis at `query-gateway` with HTTP `429 Too Many Requests` and `Retry-After`.
- **Error Hygiene**: Never expose Java stack traces, internal hostnames, MinIO paths, or SQL details to public responses.

### 3.2 Frontend XSS and Link Safety (`apps/web`)

Because titles, URLs, and snippets originate from arbitrary crawled web pages:

- **Zero Raw HTML Rendering**: `fetcher-worker` strips HTML tags during extraction; `search-shard-node` stores plain text snippets. Never pass crawled strings into `dangerouslySetInnerHTML`.
- **Structured Highlighting**: Return highlight positions as character offset tuples `(start, end)` or pre-split plain text tokens so Next.js renders `<mark>` safely around escaped JSX text nodes.
- **URL Scheme Validation**: Both backend and Next.js must verify result URLs start with `http://` or `https://` before rendering `<a href>` (blocking `javascript:` or `data:` links). Links include `rel="noopener noreferrer nofollow"`.
- **Security Headers**: Enforce Content Security Policy (CSP), `X-Content-Type-Options: nosniff`, `Referrer-Policy: strict-origin-when-cross-origin`, and strict CORS origins.

---

## 4. Administrative Plane, Storage, and Transport Security

| Asset / Interface | Local Dev Baseline | Production / Cluster Requirement |
| :--- | :--- | :--- |
| Public Search API (`/api/v1/search`) | Open on localhost + rate limiting | TLS termination at Ingress + WAF/rate limits |
| Admin / Coordinator Control API (`/api/v1/admin/**`) | Guarded behind dev bearer token / localhost-scoped | OIDC/JWT bearer auth with RBAC role verification (`oozly-admin`) |
| Internal Service RPC (`query-gateway` -> `search-shard-node`, `fetcher-worker` -> `crawler-coordinator`) | Docker bridge network | Kubernetes `NetworkPolicy` + mTLS / internal TLS |
| PostgreSQL (`crawler`, `indexer`) | Scoped credentials per schema | Separate DB roles per schema, TLS connections, automated backups |
| MinIO / S3 | Access/secret keys via `.env` (gitignored) | Bucket-scoped IAM policies: `fetcher-worker` write `oozly-raw`; `indexer-worker` read/write `oozly-index`; `search-shard-node` read-only `oozly-index` |
| Apache Kafka | Plaintext on isolated Docker network | SASL/SCRAM-SHA-512 + TLS + topic-level ACLs |
| Secrets Management | `.env` ignored by `.gitignore`, `.env.example` template only | Kubernetes Secrets backed by External Secrets Operator / KMS; zero secrets in Git or Docker images |

---

## 5. Logging, Privacy, and Supply Chain Controls

- **Query Log Privacy**: Avoid persisting raw client IP addresses alongside user query logs in durable analytics/metrics; hash client identifiers with a rotating salt for abuse rate-limiting only, and never place raw user query strings into high-cardinality Prometheus labels.
- **Artifact Integrity**: All immutable index segments include SHA-256 file checksums inside `segment.meta`. `search-shard-node` verifies checksums after downloading from MinIO before activating any segment into query rotation.
- **Container & Dependency Hygiene**:
  - Multi-stage Docker builds running services as non-root UIDs with read-only root filesystems where possible.
  - Automated dependency vulnerability scanning and pinned base image digests in CI.
