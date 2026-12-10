# Oozly Search — Standalone Search Engine Core (`oozly-core`) Plan

> **Module:** `oozly-core` (`com.oozly.core`)
> **Constraint:** Pure Java 21 standard library only (zero Lucene, Elasticsearch, OpenSearch, Solr, or Spring Boot dependencies).
> **Scope:** Local in-memory search engine core, deterministic unit tests, CLI demo, and runnable memory/throughput benchmark harness. Distributed indexing (`indexer-worker`, `search-shard-node`) remains deferred until local correctness tests pass.

---

## 1. Module Architecture (15 Core Components)

```mermaid
flowchart LR
    Doc["1. Document Model (SearchDocument, IndexField)"] --> Analyzer["2-6. TextAnalyzer (UnicodeNorm, Tokenizer, Stopwords, Stemmer)"]
    Analyzer --> Index["7-12. FieldInvertedIndex (TermDictionary, PostingsList, TF, Positions, DocLengths)"]
    QueryText["User Query String"] --> Parser["13. QueryParser (Term, Phrase, Boolean AST)"]
    Parser --> Analyzer
    Parser --> Executor["14. QueryExecutor (Advance Intersection, Positional Phrase Check, Boolean Eval)"]
    Index --> Executor
    Executor --> Scorer["15. BM25Scorer + Top-K Min-Heap"]
```

### Package & Class Mapping

| # | Requirement | Package / Type |
| :--- | :--- | :--- |
| 1 | Document model | `com.oozly.core.model.SearchDocument`, `IndexField`, `StoredDocumentInfo` |
| 2 | Text analyzer | `com.oozly.core.analysis.TextAnalyzer`, `StandardAnalyzer`, `AnalyzedToken` |
| 3 | Unicode normalization | `com.oozly.core.analysis.UnicodeNormalizer` |
| 4 | Tokenizer | `com.oozly.core.analysis.Tokenizer`, `StandardTokenizer` |
| 5 | Stopword filtering | `com.oozly.core.analysis.StopwordFilter` |
| 6 | Stemming interface | `com.oozly.core.analysis.Stemmer`, `BasicEnglishStemmer` |
| 7 | Term dictionary | `com.oozly.core.index.TermDictionary`, `TermStats` |
| 8 | Inverted index | `com.oozly.core.index.InMemorySearchIndex`, `FieldInvertedIndex` |
| 9 | Posting lists | `com.oozly.core.index.PostingsList`, `PostingsCursor` (primitive `int[]` backed) |
| 10 | Term frequency calculation | `PostingsList.termFreqs[]` + `PostingsCursor.termFreq()` |
| 11 | Positional indexes | `PostingsList.positions[]` + `posOffsets[]` (flat primitive arrays, zero boxing) |
| 12 | Document length statistics | `com.oozly.core.index.DocumentLengthStats` |
| 13 | Query parser | `com.oozly.core.query.QueryParser`, `Query`, `TermQuery`, `PhraseQuery`, `BooleanQuery` |
| 14 | Query executor | `com.oozly.core.search.QueryExecutor`, `SearchResult`, `SearchHit` |
| 15 | Basic ranked retrieval | `com.oozly.core.search.Similarity`, `BM25Similarity` (field-weighted Okapi BM25) |
| Demo | CLI demo | `com.oozly.core.cli.OozlySearchCliDemo` |
| Bench | Memory & throughput harness | `com.oozly.core.bench.InMemoryIndexBenchmark` |

---

## 2. Data Structures & Time / Space Complexity Analysis

Let:
- $N$ = number of indexed documents
- $L$ = average number of tokens per document across fields
- $T = N \cdot L$ = total indexed token occurrences
- $V$ = vocabulary size (distinct normalized terms)
- $C$ = number of characters in an input text or query
- $\text{df}(t)$ = document frequency of term $t$
- $K$ = requested Top-K results

| Component / Operation | Data Structure | Time Complexity | Space Complexity |
| :--- | :--- | :--- | :--- |
| **Unicode Normalization** | `java.text.Normalizer` (NFC) + single pass | $O(C)$ | $O(C)$ |
| **Tokenization** | Single-pass `codePointAt` scan (no regex backtracking) | $O(C)$ | $O(L)$ tokens |
| **Stopword Filter & Stemmer** | `HashSet<String>` lookup + suffix rules | $O(1)$ per token | $O(|S|)$ static dictionary |
| **Term Dictionary Lookup** | `HashMap<String, Integer>` + sorted `String[]` snapshot | $O(1)$ amortized exact lookup; $O(\log V)$ sorted range/prefix | $O(V)$ term strings & `TermStats` |
| **Inverted Index & Postings** | Flat primitive `int[] docIds`, `int[] termFreqs`, `int[] posOffsets`, `int[] positions` (no boxed `Integer` objects) | $O(L)$ amortized per document indexed | $O(T + \sum \text{df}(t))$ (~4 bytes per position + ~12 bytes per posting doc entry) |
| **Document Length Stats** | Primitive `int[] fieldLengths` indexed by dense `internalDocId` | $O(1)$ read/update | $O(N)$ per field |
| **Single-Term Search** | `PostingsCursor` sequential scan + min-heap of size $K$ | $O(\text{df}(t) \log K)$ | $O(K)$ |
| **Boolean `AND` Intersection** | Sorted cursor `advance(target)` via binary search (`O(log df)`) starting from rarest term | $O(\text{df}_{\min} \cdot m \log \text{df}_{\max} + M \log K)$ where $m$ = clauses, $M$ = matches | $O(K)$ |
| **Phrase Query Execution** | Candidate doc intersection via `advance()` + multi-cursor positional merge verifying `pos[i] - pos[0] == delta[i]` | $O(\text{df}_{\min} \cdot m \log \text{df}_{\max} + \sum_{d \in \text{cand}} \sum_{i} \text{tf}_{d, i})$ | $O(K)$ |
| **Deleted / Replaced Doc Tracking** | `java.util.BitSet` + `Map<String, Integer>` external ID lookup | $O(1)$ check/delete | $O(N / 8)$ bytes |

### Determinism Invariants

1. Internal document IDs are assigned monotonically (`0, 1, 2, ...`) in deterministic ingestion order.
2. Re-indexing an existing `externalDocId` marks the prior `internalDocId` deleted in the `BitSet` and updates corpus length stats immediately so duplicate external IDs cannot skew TF/IDF or BM25 length normalization.
3. Ties in BM25 score are broken deterministically by `externalDocId` lexicographical ascending order.
4. Phrase queries preserve original token position gaps across removed stopwords (`Analyzer` runs identically at index time and query time), preventing false adjacent matches across omitted stopwords.

---

## 3. Failure Scenarios & Test Plan

| Scenario | Expected Handling |
| :--- | :--- |
| Empty or stopword-only document | Indexed with `length = 0`, never causes divide-by-zero when `avgDocLength == 0` |
| Empty or stopword-only query | Returns empty `SearchResult` gracefully without exceptions |
| Unbalanced quotes or dangling boolean operators (`"unclosed`, `java AND`, `AND`, `()`) | `QueryParser` throws clear `QueryParseException` with position context (or handles gracefully) |
| Duplicate `externalDocId` update | Prior internal doc is tombstoned (`BitSet`), only updated content matches queries |
| Phrase query with inverted word order or large gap | Does not match `"search engine"` against `"engine search"` or `"search ... ... engine"` |
| `NOT` exclusion alone (`NOT legacy`) | Evaluates cleanly against all live docs excluding `legacy` |
| Determinism across repeated runs | Identical corpus in identical order yields identical `docFreq`, `avgDocLength`, and exact BM25 scores |

### Verification Suites

1. `StandardAnalyzerTest`: Unicode NFC normalization, zero-width stripping, punctuation/number tokenization, stopword position gaps, stemming interface.
2. `InMemorySearchIndexTest`: Deterministic indexing, term dictionary stats, TF, positional offsets, document length stats, duplicate doc replacement, empty docs.
3. `QueryParserTest`: Term, field-qualified (`title:`, `body:`), phrase, `AND`/`OR`/`NOT`, parentheses, invalid syntax error handling.
4. `QueryExecutorAndBM25Test`: Exact BM25 ranking order (title boost > body only, higher TF saturation, length normalization), phrase match vs mismatch, boolean `AND`/`OR`/`NOT` combinations, pagination/top-K ties.
5. `OozlySearchCliDemoTest` & `InMemoryIndexBenchmarkTest`: Smoke verification of CLI demo output and benchmark runner execution.
