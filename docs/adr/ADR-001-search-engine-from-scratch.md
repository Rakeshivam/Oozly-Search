# ADR-001: Build Core Crawler and Search Libraries From Scratch in Pure Java 21

- **Status:** Accepted
- **Date:** 2026-12-10
- **Deciders:** Principal Architecture / Oozly Search Core Engineering

---

## 1. Context

Oozly Search aims to index an aspirational target of **10 million web documents** while providing complete architectural ownership over crawling mechanics, text analysis, inverted index storage, query execution, and BM25 ranking.

Early architectural choices determine both **runtime determinism** and **engineering ownership**:
1. Using an off-the-shelf distributed search engine (Elasticsearch, OpenSearch, or Apache Solr) would delegate inverted indexing, sharding, and scoring to an external cluster.
2. Embedding Apache Lucene directly inside Spring Boot services would still delegate the inverted index format, postings compression, and scoring pipeline to an external search library, while blurring framework and domain boundaries.
3. Coupling crawling rules (URL canonicalization, SSRF checks, `robots.txt`, redirects) or search algorithms directly to Spring Boot (`@Service`, Spring Data, Jackson/Web) would slow down unit testing and complicate embedding the libraries across workers, CLI tools, or JMH microbenchmarks.

---

## 2. Decision

We will **build both the crawler core and search engine core from scratch** in standalone, framework-free Maven modules targeting **Java 21**:

1. **No Elasticsearch, OpenSearch, or Solr** anywhere in the architecture.
2. **Independent `crawler-core` Library**:
   - URL normalization/canonicalization, `robots.txt` parsing and evaluation, SSRF/DNS-rebinding IP validation, redirect/conditional fetch state handling, `Retry-After` and backoff calculation, and static HTML link extraction (`Jsoup`, zero JavaScript execution).
3. **Independent `oozly-core` Search Library**:
   - Text analysis pipeline (Unicode normalization, tokenization, stop-word filtering, deterministic stemming)
   - Term dictionary and prefix block index (`terms.dict`, `terms.idx`)
   - Delta-encoded, VarInt-compressed postings lists (`postings.bin`) with skip blocks (`DocIdSetIterator` supporting `nextDoc()` and `advance(targetDocId)`)
   - Document length norms (`norms.bin`), compressed forward snippet store (`stored.bin`), and tombstone bitsets (`tombstones.bin`)
   - Query parser, AST (`TermQuery`, `BooleanQuery`, `PhraseQuery`), Document-At-A-Time (DAAT) execution engine, and Okapi BM25 scorer
4. **Strict Framework Independence**: `crawler-core` and `oozly-core` will have **zero dependencies on Spring Boot**, Spring Framework, Kafka, PostgreSQL, Redis, or MinIO SDKs. Spring Boot services (`crawler-coordinator`, `fetcher-worker`, `indexer-worker`, `search-shard-node`, `query-gateway`) interact with core libraries exclusively through narrow ports and plain Java types.

```mermaid
flowchart LR
    subgraph Adapters["Spring Boot Deployables"]
        Coord["crawler-coordinator"]
        Fetch["fetcher-worker"]
        Idx["indexer-worker"]
        Node["search-shard-node"]
        GW["query-gateway"]
    end

    subgraph Core["Pure Java 21 Core Libraries (Zero Spring Deps)"]
        CrawlCore["crawler-core (URL, Robots, SSRF, Links)"]
        SearchCore["oozly-core (Analyzer, Segments, Postings, BM25)"]
    end

    Coord --> CrawlCore
    Fetch --> CrawlCore
    Idx --> SearchCore
    Node --> SearchCore
    GW --> SearchCore
```

---

## 3. Alternatives Considered

| Option | Pros | Cons | Verdict |
| :--- | :--- | :--- | :--- |
| **Elasticsearch / OpenSearch / Solr** | Fast time-to-feature, mature cluster management | Violates non-negotiable project rule; hides search mechanics behind third-party operational magic | **Rejected** |
| **Embed Apache Lucene inside Spring services** | Battle-tested codecs and WAND execution | Bypasses implementing our own postings, term dictionary, and BM25 engine | **Rejected** |
| **Build crawl/search logic directly inside Spring Boot service modules** | Fewer Maven modules initially | Slow Spring context startup in tests, leaks framework concerns into domain rules and binary codecs | **Rejected** |
| **Pure Java 21 `crawler-core` + `oozly-core` modules from scratch** | Full control over crawl safety and binary layout, fast millisecond unit tests, portable across services | Higher initial engineering investment; requires disciplined unit/codec testing | **Accepted** |

---

## 4. Consequences

### Positive

- **Millisecond Test Feedback**: URL normalization, SSRF validation, `robots.txt` compliance, postings encoding, skip-pointer traversal, segment merging, and BM25 math execute under plain JUnit 5 without Spring or Docker.
- **Total Transparency at 10M Scale**: Every byte on disk and every heap allocation during DAAT query execution is inspectable and tunable via JMH benchmarks.
- **Clean Architecture Enforcement**: Maven module dependency rules prevent infrastructure leaks into core domain libraries.

### Negative / Tradeoffs & Mitigations

- **Custom Codec and Protocol Edge-Case Risk**: Hand-rolled URL canonicalization, `robots.txt`, VarInt/delta codecs, and skip tables can introduce subtle edge-case bugs.
  - *Mitigation*: Comprehensive unit test suites, explicit format magic headers + version bytes, and SHA-256 checksum verification on every segment file.
- **Feature Scope Discipline**: Building from scratch invites over-engineering (e.g., premature SIMD codecs or ML rankers before core crawling and search work).
  - *Mitigation*: Build and test the crawler foundation first, then build clean VByte delta postings + DAAT BM25 before profiling optimizations.
