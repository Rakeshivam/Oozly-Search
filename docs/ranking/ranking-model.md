# Oozly Search — Ranking Architecture & Scoring Limitations

> **Module:** `oozly-core` (`com.oozly.core.ranking`, `com.oozly.core.eval`)
> **Status:** Traditional Multi-Signal Retrieval Baseline (AI/ML reranking explicitly deferred until baseline metrics are benchmarked).

---

## 1. Ranking Pipeline Overview

Oozly Search scores candidate documents using modular, independently testable signals combined through an explicit **`RankingProfile`** (avoiding hidden magic constants) and inspected via the **`SearchExplanation`** API.

```mermaid
flowchart TB
    Query["Parsed Query AST + Reference Time"] --> GlobalStats["GlobalCorpusStats (Merged Across Shards)"]
    GlobalStats --> TextScorer["Text Relevance: TF-IDF / BM25 / BM25F"]
    TextScorer --> PhraseProx["Phrase & Minimum-Span Proximity Scorer"]
    TextScorer --> StructMatch["Title & Heading Coverage Scorer"]
    DocSignals["Document Signals: publishedAt, PageRank, inDegree"] --> Freshness["Freshness Exponential Decay"]
    DocSignals --> Authority["PageRank & Link Authority Scorer"]

    PhraseProx --> Combiner["CompositeRanker + SearchExplanation"]
    StructMatch --> Combiner
    Freshness --> Combiner
    Authority --> Combiner
```

---

## 2. Scoring Components & Mathematical Formulations

### 2.1 Text Relevance Algorithms

1. **TF-IDF (`TfIdfScorer`)**
   - Sublinear term frequency: $\text{tf}' = 1 + \ln(\text{tf})$ (when `tf > 0`)
   - Smoothed inverse document frequency: $\text{idf}(t) = \ln\left(1 + \frac{N}{\text{df}(t) + 1}\right)$
   - Cosine-style length normalization: $\frac{1}{\sqrt{\max(1, \text{dl}_f)}}$
   - Weighted sum across fields (`TITLE`, `HEADINGS`, `BODY`).
2. **Okapi BM25 (`BM25Scorer`)**
   - $\text{idf}(t) = \ln\left(1 + \frac{N - \text{df}(t) + 0.5}{\text{df}(t) + 0.5}\right)$
   - Field-independent saturation + length normalization (`k1`, `b`) multiplied by per-field weight $w_f$.
3. **BM25F (`BM25FScorer`)**
   - Computes length-normalized pseudo-term-frequency *across* all matching fields first:
     $$\widetilde{\text{tf}}_{d}(t) = \sum_{f} w_f \cdot \frac{\text{tf}_{d,f}(t)}{1 - b_f + b_f \cdot \frac{\text{dl}_{d,f}}{\text{avgdl}_f}}$$
   - Applies a **single** saturation function over $\widetilde{\text{tf}}_d(t)$, preventing double-counting saturation when a term appears once in `TITLE`, once in `HEADINGS`, and once in `BODY`.

### 2.2 Positional & Structural Signals

4. **Phrase Matching (`PhraseAndProximityScorer`)**: Rewards exact ordered token sequences (`pos[i] - pos[0] == relOffset[i]`) via $\text{phraseWeight} \cdot \ln(1 + \text{phraseCount})$.
5. **Minimum-Span Proximity (`PositionWindowFinder`)**: Finds the smallest token window $W_{\min}$ covering all matched query terms in a field (`O(M log K)` priority-queue scan across sorted positions) and scores $\text{proximityWeight} \cdot \frac{1}{1 + (W_{\min} - m)}$.
6. **Title & Heading Matching (`TitleAndHeadingMatchScorer`)**: Computes query-term coverage ratio in `TITLE` and `HEADINGS`, plus an optional ordered-title/heading match bonus.

### 2.3 Query-Independent Priors

7. **Freshness (`FreshnessScorer`)**: Exponential half-life decay over document age relative to query evaluation time (`referenceNow`):
   $$\text{freshness}(d) = w_{\text{fresh}} \cdot \exp\left(-\ln(2) \cdot \frac{\max(0, \text{ageDays})}{\text{halfLifeDays}}\right)$$
8. **PageRank-Inspired Graph Analysis (`PageRankAnalyzer`)**: Power iteration over the directed hyperlink graph with damping factor $d$ (default `0.85`), dangling-node mass redistribution, self-loop filtering, and parallel-edge deduplication.
9. **Link Authority (`LinkAuthorityScorer`)**: Combines PageRank lift (`pageRank / (1/N)`) and $\ln(1 + \text{inDegree})$ under `RankingProfile` weights. Query-independent priors (`Freshness` + `LinkAuthority`) are applied **only to textually matched candidates** so off-topic high-PageRank hubs cannot hijack unrelated queries.

### 2.4 Distributed Global Corpus Statistics

`ShardCorpusStats` captures per-shard `(docCount, fieldTokenSums, queryTermDocFreqs)` and merges them via `GlobalCorpusStats.merge(shards)` into exact global $N$, global $\text{avgdl}_f$, and global $\text{df}_f(t)$, ensuring consistent BM25/BM25F/TF-IDF scores across distributed shards.

---

## 3. Known Scoring Limitations

1. **Short-Field Length Normalization Sensitivity**: Headings and titles often contain 1–8 tokens; aggressive $b_f$ values near `1.0` can penalize descriptive multi-clause titles or slightly longer `<h2>` chains. `RankingProfile` keeps per-field $b_f$ tunable (`b_title`, `b_headings`, `b_body`).
2. **Freshness Bias Against Evergreen References**: Uniform exponential age decay can demote canonical foundational documentation or older RFCs for queries with no temporal intent (e.g., `"okapi bm25 formula"`). Time-agnostic queries should use mild freshness weights or intent-specific profiles.
3. **Link-Graph Boundary & Link-Spam Exposure**: PageRank computed over a partial crawl subgraph under-estimates external authority for boundary nodes and over-rewards tightly interlinked internal navigation rings unless host-level normalization or spam filtering is added.
4. **Lexical Gap (No Semantic / Synonym Expansion Yet)**: Traditional BM25F/phrase/proximity scoring relies on exact stemmed lexical overlap; vocabulary mismatch (e.g., `"container crash"` vs `"pod OOMKilled"`) is not bridged until synonym expansion or benchmarked neural reranking is introduced.
5. **Evaluation Set Scale**: The built-in TREC-style relevance dataset (`corpus.tsv`, `qrels.tsv`, `links.tsv`) provides reproducible regression checks for Precision@10, Recall@10, MRR, and NDCG@10, but does not replace large-scale human evaluation on real web crawls.

---

## 4. Relevance Evaluation Metrics

Implemented in `com.oozly.core.eval`:
- **Precision@10**
- **Recall@10**
- **MRR (Mean Reciprocal Rank)**
- **NDCG@10** ($\text{DCG}@10 / \text{IDCG}@10$ using exponential gain $2^{\text{rel}} - 1$)
- **Profile Comparison Runner** (`RankingEvaluationRunner`) to compare `TF_IDF`, `BM25`, `BM25F`, `BM25F + Phrase/Proximity`, and `Full Composite` side-by-side before tuning or adding ML rerankers.
