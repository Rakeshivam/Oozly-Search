package com.oozly.core.ranking;

import com.oozly.core.analysis.TextAnalyzer;
import com.oozly.core.index.PostingsCursor;
import com.oozly.core.index.SearchableSegment;
import com.oozly.core.model.IndexField;
import com.oozly.core.model.StoredDocumentInfo;
import com.oozly.core.query.Query;
import com.oozly.core.query.QueryParser;
import com.oozly.core.search.SearchHit;
import com.oozly.core.search.SearchResult;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Multi-signal composite ranking engine combining TF-IDF / BM25 / BM25F, phrase matching,
 * proximity scoring, title/heading matching, freshness decay, and PageRank/link authority
 * using global corpus statistics and explainable SearchExplanation output.
 */
public final class RankedSearchEngine {

    private final List<SearchableSegment> segments;
    private final QueryParser parser;
    private final PageRankAnalyzer.GraphAuthorityResult authorityGraph;
    private final Clock clock;

    private final TfIdfScorer tfIdfScorer = new TfIdfScorer();
    private final BM25Scorer bm25Scorer = new BM25Scorer();
    private final BM25FScorer bm25FScorer = new BM25FScorer();
    private final PhraseAndProximityScorer phraseAndProximityScorer = new PhraseAndProximityScorer();
    private final TitleAndHeadingMatchScorer titleAndHeadingScorer = new TitleAndHeadingMatchScorer();
    private final FreshnessScorer freshnessScorer = new FreshnessScorer();
    private final LinkAuthorityScorer linkAuthorityScorer = new LinkAuthorityScorer();

    public RankedSearchEngine(
            List<? extends SearchableSegment> segments,
            TextAnalyzer analyzer,
            PageRankAnalyzer.GraphAuthorityResult authorityGraph,
            Clock clock
    ) {
        this.segments = segments == null ? List.of() : List.copyOf(segments);
        this.parser = new QueryParser(Objects.requireNonNull(analyzer, "analyzer must not be null"));
        this.authorityGraph = authorityGraph != null
                ? authorityGraph
                : new PageRankAnalyzer.GraphAuthorityResult(Map.of(), Map.of(), 0, 0.0);
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    public SearchResult search(String rawQuery, int topK, RankingProfile profile) {
        return search(rawQuery, topK, profile, false, null);
    }

    public SearchResult searchWithExplanations(String rawQuery, int topK, RankingProfile profile) {
        return search(rawQuery, topK, profile, true, null);
    }

    public SearchResult search(
            String rawQuery,
            int topK,
            RankingProfile profile,
            boolean includeExplanations,
            GlobalCorpusStats precomputedGlobalStats
    ) {
        Objects.requireNonNull(profile, "profile must not be null");
        if (topK < 0) {
            throw new IllegalArgumentException("topK must be >= 0");
        }
        long startNanos = System.nanoTime();
        Query parsed = parser.parse(rawQuery);
        if (parsed instanceof Query.MatchNoneQuery || topK == 0 || segments.isEmpty()) {
            return new SearchResult(List.of(), 0L, System.nanoTime() - startNanos);
        }

        List<QueryTermSpec> positiveSpecs = new ArrayList<>();
        collectPositiveTerms(parsed, positiveSpecs);

        Set<String> allTerms = new LinkedHashSet<>();
        List<String> orderedUniqueTerms = new ArrayList<>();
        for (QueryTermSpec spec : positiveSpecs) {
            allTerms.add(spec.term());
            if (!orderedUniqueTerms.contains(spec.term())) {
                orderedUniqueTerms.add(spec.term());
            }
        }
        List<String> orderedTerms = positiveSpecs.stream().map(QueryTermSpec::term).toList();

        GlobalCorpusStats corpusStats = precomputedGlobalStats != null
                ? precomputedGlobalStats
                : GlobalCorpusStats.fromSegments(segments, allTerms);

        if (corpusStats.totalDocuments() == 0) {
            return new SearchResult(List.of(), 0L, System.nanoTime() - startNanos);
        }

        Instant referenceNow = clock.instant();
        Comparator<RankedCandidate> minHeapOrder = Comparator
                .comparingDouble(RankedCandidate::score)
                .thenComparing(RankedCandidate::externalDocId, Comparator.reverseOrder());
        PriorityQueue<RankedCandidate> minHeap = new PriorityQueue<>(Math.max(1, topK) + 1, minHeapOrder);
        long totalHits = 0L;

        try {
            for (SearchableSegment segment : segments) {
                if (segment.liveDocCount() == 0) {
                    continue;
                }
                Set<Integer> matchedDocs = findMatchingDocsInSegment(parsed, segment);
                if (matchedDocs.isEmpty()) {
                    continue;
                }

                // Materialize term TFs & positions for matched documents in this segment only.
                Map<Integer, DocTermData> matchedData = collectDocTermData(segment, matchedDocs, positiveSpecs);

                for (Integer localDocId : matchedDocs) {
                    if (!segment.isLive(localDocId)) {
                        continue;
                    }
                    totalHits++;
                    StoredDocumentInfo docInfo = segment.storedDocument(localDocId);
                    DocTermData termData = matchedData.getOrDefault(localDocId, DocTermData.empty());
                    SearchExplanation explanation = scoreAndExplainCandidate(
                            docInfo, segment, localDocId, positiveSpecs, orderedUniqueTerms, orderedTerms,
                            termData, corpusStats, profile, referenceNow
                    );
                    RankedCandidate candidate = new RankedCandidate(
                            docInfo.externalDocId(),
                            explanation.totalScore(),
                            docInfo,
                            includeExplanations ? explanation : null
                    );
                    if (minHeap.size() < topK) {
                        minHeap.offer(candidate);
                    } else if (minHeapOrder.compare(candidate, minHeap.peek()) > 0) {
                        minHeap.poll();
                        minHeap.offer(candidate);
                    }
                }
            }
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed executing ranked search", ex);
        }

        List<SearchHit> orderedHits = new ArrayList<>(minHeap.size());
        while (!minHeap.isEmpty()) {
            RankedCandidate polled = minHeap.poll();
            orderedHits.add(new SearchHit(
                    polled.externalDocId(),
                    polled.score(),
                    polled.info().title(),
                    polled.info().snippet(),
                    polled.explanation()
            ));
        }
        Collections.reverse(orderedHits);
        return new SearchResult(orderedHits, totalHits, System.nanoTime() - startNanos);
    }

    /**
     * Explains why a specific document received its score for the given query and profile.
     */
    public Optional<SearchExplanation> explain(String rawQuery, String externalDocId, RankingProfile profile) {
        Objects.requireNonNull(externalDocId, "externalDocId must not be null");
        SearchResult full = searchWithExplanations(rawQuery, Math.max(100, segments.stream()
                .mapToInt(SearchableSegment::liveDocCount).sum()), profile);
        for (SearchHit hit : full.hits()) {
            if (externalDocId.equals(hit.docId())) {
                return Optional.ofNullable(hit.explanation());
            }
        }
        return Optional.empty();
    }

    private SearchExplanation scoreAndExplainCandidate(
            StoredDocumentInfo docInfo,
            SearchableSegment segment,
            int localDocId,
            List<QueryTermSpec> positiveSpecs,
            List<String> orderedUniqueTerms,
            List<String> orderedTerms,
            DocTermData termData,
            GlobalCorpusStats corpusStats,
            RankingProfile profile,
            Instant referenceNow
    ) {
        Map<IndexField, Integer> docLengths = new EnumMap<>(IndexField.class);
        for (IndexField field : IndexField.values()) {
            docLengths.put(field, segment.docLength(field, localDocId));
        }

        // Deduplicate term specs by term; null means match across any field (Map.merge throws NPE on null values).
        Map<String, IndexField> uniqueSpecMap = new LinkedHashMap<>();
        for (QueryTermSpec spec : positiveSpecs) {
            String termKey = spec.term();
            IndexField incomingField = spec.fieldOrNull();
            if (!uniqueSpecMap.containsKey(termKey)) {
                uniqueSpecMap.put(termKey, incomingField);
            } else {
                IndexField existingField = uniqueSpecMap.get(termKey);
                if (existingField != null && (incomingField == null || !existingField.equals(incomingField))) {
                    uniqueSpecMap.put(termKey, null);
                }
            }
        }

        double textScore = 0.0;
        List<SearchExplanation.SignalContribution> termDetails = new ArrayList<>();
        for (Map.Entry<String, IndexField> entry : uniqueSpecMap.entrySet()) {
            String term = entry.getKey();
            IndexField fieldConstraint = entry.getValue();
            Map<IndexField, Integer> effectiveTfs = filterTfs(termData.tfsByField(), term, fieldConstraint);

            SearchExplanation.SignalContribution contrib = switch (profile.textModel()) {
                case TF_IDF -> tfIdfScorer.explainTermAcrossFields(
                        term, effectiveTfs, docLengths, corpusStats, profile);
                case BM25 -> bm25Scorer.explainTermAcrossFields(
                        term, effectiveTfs, docLengths, corpusStats, profile);
                case BM25F -> bm25FScorer.explainTerm(
                        term, effectiveTfs, docLengths, corpusStats, profile);
            };
            textScore += contrib.score();
            termDetails.add(contrib);
        }

        List<SearchExplanation.SignalContribution> topComponents = new ArrayList<>();
        topComponents.add(new SearchExplanation.SignalContribution(
                "textRelevance(" + profile.textModel().name() + ")",
                textScore,
                "corpus-wide " + profile.textModel().name() + " relevance",
                termDetails
        ));

        double total = textScore;

        SearchExplanation.SignalContribution phraseProx = phraseAndProximityScorer.evaluate(
                orderedTerms, termData.positionsByField(), profile);
        if (phraseProx.score() != 0.0 || profile.phraseWeight() > 0.0 || profile.proximityWeight() > 0.0) {
            total += phraseProx.score();
            topComponents.add(phraseProx);
        }

        SearchExplanation.SignalContribution structMatch = titleAndHeadingScorer.evaluate(
                orderedUniqueTerms, orderedTerms, termData.positionsByField(), profile);
        if (structMatch.score() != 0.0 || profile.titleCoverageWeight() > 0.0
                || profile.headingCoverageWeight() > 0.0 || profile.titleExactPhraseBonus() > 0.0) {
            total += structMatch.score();
            topComponents.add(structMatch);
        }

        SearchExplanation.SignalContribution freshness = freshnessScorer.evaluate(
                docInfo.publishedAt(), referenceNow, profile);
        if (freshness.score() != 0.0 || profile.freshnessWeight() > 0.0) {
            total += freshness.score();
            topComponents.add(freshness);
        }

        double pageRank = authorityGraph.pageRankScores().getOrDefault(docInfo.externalDocId(), 0.0);
        int inDegree = Math.max(
                docInfo.inboundLinkCount(),
                authorityGraph.inDegrees().getOrDefault(docInfo.externalDocId(), 0)
        );
        SearchExplanation.SignalContribution authority = linkAuthorityScorer.evaluate(
                corpusStats.totalDocuments(), pageRank, inDegree, profile);
        if (authority.score() != 0.0 || profile.pageRankWeight() > 0.0 || profile.inDegreeWeight() > 0.0) {
            total += authority.score();
            topComponents.add(authority);
        }

        return new SearchExplanation(docInfo.externalDocId(), total, profile.name(), topComponents);
    }

    private static Map<IndexField, Integer> filterTfs(
            Map<IndexField, Map<String, Integer>> tfsByField,
            String term,
            IndexField constraint
    ) {
        Map<IndexField, Integer> map = new EnumMap<>(IndexField.class);
        if (constraint != null) {
            map.put(constraint, tfsByField.getOrDefault(constraint, Map.of()).getOrDefault(term, 0));
        } else {
            for (IndexField field : IndexField.values()) {
                map.put(field, tfsByField.getOrDefault(field, Map.of()).getOrDefault(term, 0));
            }
        }
        return map;
    }

    private static Map<Integer, DocTermData> collectDocTermData(
            SearchableSegment segment,
            Set<Integer> targetDocs,
            List<QueryTermSpec> positiveSpecs
    ) throws IOException {
        Map<Integer, DocTermData> result = new HashMap<>();
        Set<String> uniqueTerms = new HashSet<>();
        for (QueryTermSpec spec : positiveSpecs) {
            uniqueTerms.add(spec.term());
        }

        for (IndexField field : IndexField.values()) {
            for (String term : uniqueTerms) {
                Optional<PostingsCursor> cursorOpt = segment.liveCursor(field, term);
                if (cursorOpt.isEmpty()) {
                    continue;
                }
                PostingsCursor cursor = cursorOpt.get();
                int docId;
                while ((docId = cursor.nextDoc()) != PostingsCursor.NO_MORE_DOCS) {
                    if (targetDocs.contains(docId)) {
                        DocTermData data = result.computeIfAbsent(docId, ignored -> DocTermData.create());
                        data.record(field, term, cursor.termFreq(), cursor.copyPositions());
                    }
                }
            }
        }
        return result;
    }

    private static Set<Integer> findMatchingDocsInSegment(Query query, SearchableSegment segment) throws IOException {
        if (query instanceof Query.MatchNoneQuery) {
            return Set.of();
        }
        if (query instanceof Query.TermQuery tq) {
            Set<Integer> docs = new HashSet<>();
            if (tq.field() != null) {
                collectTermDocs(segment, tq.field(), tq.analyzedTerm(), docs);
            } else {
                for (IndexField f : IndexField.values()) {
                    collectTermDocs(segment, f, tq.analyzedTerm(), docs);
                }
            }
            return docs;
        }
        if (query instanceof Query.PhraseQuery pq) {
            Set<Integer> docs = new HashSet<>();
            if (pq.field() != null) {
                collectPhraseDocs(segment, pq.field(), pq.terms(), docs);
            } else {
                for (IndexField f : IndexField.values()) {
                    collectPhraseDocs(segment, f, pq.terms(), docs);
                }
            }
            return docs;
        }
        if (query instanceof Query.BooleanQuery bq) {
            List<Query> must = new ArrayList<>();
            List<Query> should = new ArrayList<>();
            List<Query> mustNot = new ArrayList<>();
            for (Query.BooleanQuery.BooleanClause c : bq.clauses()) {
                switch (c.occur()) {
                    case MUST -> must.add(c.query());
                    case SHOULD -> should.add(c.query());
                    case MUST_NOT -> mustNot.add(c.query());
                }
            }

            Set<Integer> matched;
            if (!must.isEmpty()) {
                matched = new HashSet<>(findMatchingDocsInSegment(must.get(0), segment));
                for (int i = 1; i < must.size(); i++) {
                    if (matched.isEmpty()) {
                        return Set.of();
                    }
                    matched.retainAll(findMatchingDocsInSegment(must.get(i), segment));
                }
            } else if (!should.isEmpty()) {
                matched = new HashSet<>();
                for (Query s : should) {
                    matched.addAll(findMatchingDocsInSegment(s, segment));
                }
            } else if (!mustNot.isEmpty()) {
                matched = new HashSet<>();
                for (int id = 0; id < segment.maxDocIdExclusive(); id++) {
                    if (segment.isLive(id)) {
                        matched.add(id);
                    }
                }
            } else {
                return Set.of();
            }

            for (Query mn : mustNot) {
                if (!matched.isEmpty()) {
                    matched.removeAll(findMatchingDocsInSegment(mn, segment));
                }
            }
            return matched;
        }
        return Set.of();
    }

    private static void collectTermDocs(SearchableSegment segment, IndexField field, String term, Set<Integer> out)
            throws IOException {
        Optional<PostingsCursor> opt = segment.liveCursor(field, term);
        if (opt.isEmpty()) {
            return;
        }
        PostingsCursor cursor = opt.get();
        int doc;
        while ((doc = cursor.nextDoc()) != PostingsCursor.NO_MORE_DOCS) {
            out.add(doc);
        }
    }

    private static void collectPhraseDocs(
            SearchableSegment segment,
            IndexField field,
            List<Query.PhraseQuery.PhraseTerm> terms,
            Set<Integer> out
    ) throws IOException {
        if (terms.isEmpty()) {
            return;
        }
        int m = terms.size();
        PostingsCursor[] cursors = new PostingsCursor[m];
        int[] deltas = new int[m];
        for (int i = 0; i < m; i++) {
            Optional<PostingsCursor> opt = segment.liveCursor(field, terms.get(i).analyzedTerm());
            if (opt.isEmpty()) {
                return;
            }
            cursors[i] = opt.get();
            deltas[i] = terms.get(i).relativePosition();
        }
        int doc = cursors[0].nextDoc();
        while (doc != PostingsCursor.NO_MORE_DOCS) {
            boolean aligned = true;
            for (int i = 0; i < m; i++) {
                int cDoc = cursors[i].docId();
                if (cDoc < doc) {
                    cDoc = cursors[i].advance(doc);
                }
                if (cDoc == PostingsCursor.NO_MORE_DOCS) {
                    return;
                }
                if (cDoc > doc) {
                    doc = cDoc;
                    aligned = false;
                    break;
                }
            }
            if (aligned) {
                if (hasExactPhraseMatch(cursors, deltas)) {
                    out.add(doc);
                }
                doc = cursors[0].nextDoc();
            }
        }
    }

    private static boolean hasExactPhraseMatch(PostingsCursor[] cursors, int[] deltas) {
        int m = cursors.length;
        int[] idx = new int[m];
        int[] tfs = new int[m];
        for (int i = 0; i < m; i++) {
            tfs[i] = cursors[i].termFreq();
        }
        for (int i0 = 0; i0 < tfs[0]; i0++) {
            int p0 = cursors[0].positionAt(i0);
            boolean matched = true;
            for (int k = 1; k < m; k++) {
                int target = p0 + deltas[k];
                int pIdx = idx[k];
                while (pIdx < tfs[k] && cursors[k].positionAt(pIdx) < target) {
                    pIdx++;
                }
                idx[k] = pIdx;
                if (pIdx >= tfs[k]) {
                    return false;
                }
                if (cursors[k].positionAt(pIdx) != target) {
                    matched = false;
                    break;
                }
            }
            if (matched) {
                return true;
            }
        }
        return false;
    }

    private static void collectPositiveTerms(Query query, List<QueryTermSpec> out) {
        if (query instanceof Query.TermQuery tq) {
            out.add(new QueryTermSpec(tq.analyzedTerm(), tq.field()));
        } else if (query instanceof Query.PhraseQuery pq) {
            for (Query.PhraseQuery.PhraseTerm pt : pq.terms()) {
                out.add(new QueryTermSpec(pt.analyzedTerm(), pq.field()));
            }
        } else if (query instanceof Query.BooleanQuery bq) {
            for (Query.BooleanQuery.BooleanClause c : bq.clauses()) {
                if (c.occur() != Query.BooleanQuery.Occur.MUST_NOT) {
                    collectPositiveTerms(c.query(), out);
                }
            }
        }
    }

    private record QueryTermSpec(String term, IndexField fieldOrNull) {
    }

    private record RankedCandidate(String externalDocId, double score, StoredDocumentInfo info, SearchExplanation explanation) {
    }

    private static final class DocTermData {
        private static final DocTermData EMPTY = new DocTermData(Map.of(), Map.of());

        private final Map<IndexField, Map<String, Integer>> tfsByField;
        private final Map<IndexField, Map<String, int[]>> positionsByField;

        private DocTermData(
                Map<IndexField, Map<String, Integer>> tfsByField,
                Map<IndexField, Map<String, int[]>> positionsByField
        ) {
            this.tfsByField = tfsByField;
            this.positionsByField = positionsByField;
        }

        static DocTermData create() {
            return new DocTermData(new EnumMap<>(IndexField.class), new EnumMap<>(IndexField.class));
        }

        static DocTermData empty() {
            return EMPTY;
        }

        void record(IndexField field, String term, int tf, int[] positions) {
            tfsByField.computeIfAbsent(field, ignored -> new HashMap<>()).put(term, tf);
            positionsByField.computeIfAbsent(field, ignored -> new HashMap<>()).put(term, positions);
        }

        Map<IndexField, Map<String, Integer>> tfsByField() {
            return tfsByField;
        }

        Map<IndexField, Map<String, int[]>> positionsByField() {
            return positionsByField;
        }
    }
}
