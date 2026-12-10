# Oozly Search — Security Threat Model

> **Methodology:** STRIDE + Trust-Boundary Analysis verified directly against source code in `crawler-core`, `oozly-core`, `services/*`, `apps/search-web`, and `apps/oozly-studio`.

---

## 1. Trust Boundaries & Data Flow Security Architecture

```mermaid
flowchart TB
    UntrustedWeb["Zone 0: Untrusted External Web\n(Hostile HTML, Malicious Redirects, DNS Rebinding)"]
    PublicUser["Zone 1: Public Search Users\n(Browser / Unauthenticated Search Queries)"]
    StudioOperator["Zone 2: Authenticated Operators\n(VIEWER / OPERATOR / ADMIN)"]

    subgraph Edge["Zone 3: Next.js BFF & Gateway Edge"]
        SearchWeb["apps/search-web (:3000)\nServer BFF Only"]
        StudioApp["apps/oozly-studio (:3001)\nHMAC-SHA256 Cookie + RBAC"]
    end

    subgraph InternalMesh["Zone 4: Internal Service Plane (:8081..:8091)"]
        QC["Query Coordinator (:8086)"]
        IM["Index Manager (:8085)"]
        Rank["Ranking Service (:8087)"]
        Shards["Search Shard Nodes (:8090, :8091)"]
        Coord["Crawler Coordinator (:8081)"]
        Fetcher["Fetcher Worker (:8082) - DMZ Egress"]
        DocProc["Document Processor (:8083)"]
        Indexer["Indexing Worker (:8084)"]
    end

    subgraph Stateful["Zone 5: Stateful Stores"]
        PG["PostgreSQL (:5432)"]
        Kafka["Apache Kafka (:9092)"]
        MinIO["MinIO / S3 (:9000)"]
        Redis["Redis (:6379)"]
    end

    PublicUser --> SearchWeb
    StudioOperator --> StudioApp
    SearchWeb -->|Server BFF Only| QC
    StudioApp -->|RBAC Gated BFF| Coord & IM & Indexer & QC
    Fetcher -->|Pinned IP + Redirect Check| UntrustedWeb
    QC --> IM & Rank & Shards
    InternalMesh --> Stateful
```

---

## 2. STRIDE Analysis by Component

### 2.1 Crawler Egress (`crawler-core` & `fetcher-worker`)
- **Threats:**
  - **SSRF / Cloud Metadata Theft (Information Disclosure / Elevation):** Attackers seed or `302` redirect URLs toward `169.254.169.254`, `127.0.0.1`, `[::1]`, RFC1918 subnets, `::ffff:127.0.0.1`, or `metadata.google.internal`.
  - **TOCTOU DNS Rebinding:** Attacker DNS returns public IP on initial check, then `127.0.0.1` on second lookup at TCP socket open.
  - **Compression / Resource Exhaustion DoS:** Slowloris connections, infinite redirect loops, multi-gigabyte gzip bombs, or malicious JS payloads.
- **Verified Existing Controls:**
  - `SsrfAddressValidator` ([SsrfAddressValidator.java](../../crawler-core/src/main/java/com/oozly/crawler/core/security/SsrfAddressValidator.java)) explicitly blocks `0.0.0.0/8`, `10.0.0.0/8`, `100.64.0.0/10`, `127.0.0.0/8`, `169.254.0.0/16`, `172.16.0.0/12`, `192.168.0.0/16`, multicast, link-local, ULA IPv6, IPv4-mapped IPv6, and internal domain suffixes (`.localhost`, `.local`, `.internal`).
  - `PinningDnsResolver` ([PinningDnsResolver.java](../../crawler-core/src/main/java/com/oozly/crawler/core/security/PinningDnsResolver.java)) pins the validated `InetAddress[]` inside a single-request `ThreadLocal` scope so Apache HttpClient 5 connects exclusively to the validated IP.
  - `RedirectingFetchExecutor` caps redirects (`5` hops), revalidates `robots.txt` + scope + SSRF on every hop, caps body bytes (`5 MB`), enforces connect/socket timeouts (`3s` / `10s`), and parses strictly static HTML with Jsoup (zero JS execution).
- **Remaining Hardening Gap:** Enforce Kubernetes egress `NetworkPolicy` blocking RFC1918 CIDRs and `169.254.169.254/32` at the kernel network level in case of JVM dependency vulnerability. Ensure `oozly.fetcher.allow-loopback-for-test=false` in all non-test configs.

### 2.2 Public Search Web (`apps/search-web`)
- **Threats:**
  - **Stored XSS via Crawled Snippets/Titles/URLs:** Malicious crawled sites embed `<script>` payloads in `<title>` or `javascript:alert(1)` inside canonical/result links.
  - **Internal Topology Disclosure:** Leaking coordinator URLs or internal credentials into client JS bundles.
  - **Query Coordinator Overload / ReDoS:** Expensive regex or oversized payloads.
- **Verified Existing Controls:**
  - Zero `dangerouslySetInnerHTML`: [sanitize.ts](../../apps/search-web/src/lib/sanitize.ts) escapes regex metacharacters and produces structured JSX highlight segments rendered as standard escaped React `<mark>` children.
  - [sanitizeExternalHttpUrl](../../apps/search-web/src/lib/sanitize.ts) allows strictly `http:` and `https:` schemes, rejecting `javascript:`, `data:`, `file:`, and malformed URLs (`rel="noopener noreferrer nofollow"` on anchors).
  - Server-side BFF proxying ([server-config.ts](../../apps/search-web/src/lib/server-config.ts)) keeps `OOZLY_QUERY_COORDINATOR_URL` and `OOZLY_INTERNAL_API_TOKEN` out of browser bundles.

### 2.3 Admin Control Plane (`apps/oozly-studio`)
- **Threats:**
  - **Session Forgery / Privilege Escalation (`Tampering` / `Elevation of Privilege`):** Unauthenticated users invoking `POST /api/studio/actions/seeds`, `/flush`, `/reconcile`, or `VIEWER` accounts forging `ADMIN` cookies.
  - **Hardcoded Default Secrets Deployed to Production:** Accidentally running dev fallback credentials publicly.
- **Verified Existing Controls:**
  - [auth.ts](../../apps/oozly-studio/src/lib/auth.ts): HMAC-SHA256 signed HTTP-only `SameSite=Lax` cookie (`oozly_studio_session`) verified with `crypto.timingSafeEqual`.
  - **Fail-Closed in Production:** When `NODE_ENV === "production"`, `getSessionSecret()` throws unless `OOZLY_STUDIO_SESSION_SECRET` (>=16 chars) is set, and `loadStudioUsers()` returns empty (`[]`, rejecting all logins) unless `OOZLY_STUDIO_USERS_JSON` is explicitly provisioned.
  - Server-side RBAC enforcement via `requireApiSession("OPERATOR")` on mutating routes (`401`/`403` verified in [auth.test.ts](../../apps/oozly-studio/src/lib/auth.test.ts)).
- **Remaining Hardening Gap:** Add account lockout / IP rate limiting on `POST /api/auth/login` (brute-force protection) and wire corporate OIDC/SSO integration for multi-user enterprise deployments.

### 2.4 Backend Internal Service Plane & Storage (`services/*`, Kafka, PostgreSQL, MinIO)
- **Critical Pre-Production Findings:**
  1. **`[BLOCKER]` No Service-Side Auth on Internal / Admin HTTP APIs:** Services `8081..8091` expose `/internal/**`, `/api/v1/admin/**`, `/api/v1/seeds`, and `/actuator/metrics` without validating `X-Internal-Token` or mTLS client certificates. Anyone with network access to backend ports can flush shards, trigger reconciliations, or inject crawl seeds directly bypassing Oozly Studio RBAC.
  2. **`[HIGH]` Plaintext Internal Transport & Default Dev Credentials:** `docker-compose.yml` and `application.yml` run Kafka (`PLAINTEXT`), MinIO (`http://`), and PostgreSQL (`sslmode=disable`) with documented dev credentials (`oozly_dev_password`, `oozlysecret123`).
  3. **`[MEDIUM]` Segment Integrity vs Cache Tampering:** `oozly-core` protects segments with CRC32 trailers + SHA-256 digests in `segment.meta`. However, if an attacker gains write access to MinIO `oozly-index`, they could upload a self-consistent forged manifest + segment pair. Strict per-service MinIO IAM scoping (`indexer-worker` RW `oozly-index`, `search-shard-node` RO `oozly-index`, `document-processor` RW `oozly-raw`) limits blast radius.

---

## 3. Pre-Production Security Release Gates

| Priority | Control Required Before Public Internet / Multi-Tenant Exposure | Verification Method |
| :---: | :--- | :--- |
| **P0** | Add Spring Filter / Security interceptor verifying `X-Internal-Token` (or Istio/Linkerd strict mTLS) on `/internal/**`, `/api/v1/admin/**`, and `/api/v1/seeds` | Integration tests asserting HTTP `401/403` without valid internal token/mTLS |
| **P0** | Enforce Kubernetes `NetworkPolicy`: default-deny ingress between zones; deny RFC1918/metadata egress from `fetcher-worker` | K8s `NetworkPolicy` dry-run + pod curl SSRF regression check |
| **P0** | Rotate & inject PostgreSQL, MinIO, Kafka SCRAM-SHA-512, and `OOZLY_STUDIO_SESSION_SECRET` / `OOZLY_STUDIO_USERS_JSON` via KMS/External Secrets; prohibit `NODE_ENV=production` boot with dev passwords | Startup assertion / CI policy check |
| **P1** | Add login rate-limiting on `apps/oozly-studio` `/api/auth/login` and WAF/Redis rate limiting on `apps/search-web` `/api/search` | Automated `429 Too Many Requests` functional test |
| **P1** | Restrict `/actuator/prometheus` and `/actuator/metrics` to internal monitoring CIDR only (never public Ingress) | Ingress config + external probe returning `404`/`403` |
