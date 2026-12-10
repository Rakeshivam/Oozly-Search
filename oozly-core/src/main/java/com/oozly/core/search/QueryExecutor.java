package com.oozly.core.search;

import com.oozly.core.analysis.StandardAnalyzer;
import com.oozly.core.analysis.TextAnalyzer;
import com.oozly.core.index.InMemorySearchIndex;
import com.oozly.core.index.PostingsCursor;
import com.oozly.core.index.SearchableSegment;
import com.oozly.core.model.IndexField;
import com.oozly.core.model.StoredDocumentInfo;
import com.oozly.core.query.Query;
import com.oozly.core.query.QueryParser;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.PriorityQueue;

/**
 * Executes parsed queries across one or more SearchableSegments using global corpus BM25 statistics.
 *
 * <p>Top-K collection complexity: O(M log K) time and O(K) heap space where M is matched documents.
 */
public final class QueryExecutor {

    private final List<SearchableSegment> defaultSegments;
    private final BM25Similarity similarity;
    private final QueryParser parser;

    public QueryExecutor(InMemorySearchIndex index) {
        this(index, new BM25Similarity(), new QueryParser(index.analyzer()));
    }

    public QueryExecutor(InMemorySearchIndex index, BM25Similarity similarity, QueryParser parser) {
        this(List.of(Objects.requireNonNull(index, "index must not be null")), similarity, parser);
    }

    public QueryExecutor(TextAnalyzer analyzer) {
        this(List.of(), new BM25Similarity(), new QueryParser(analyzer));
    }

    public QueryExecutor(List<SearchableSegment> segments, BM25Similarity similarity, QueryParser parser) {
        this.defaultSegments = segments == null ? List.of() : List.copyOf(segments);
        this.similarity = Objects.requireNonNull(similarity, "similarity must not be null");
        this.parser = Objects.requireNonNull(parser, "parser must not be null");
    }

    public SearchResult search(String rawQuery, int topK) {
        return search(defaultSegments, parser.parse(rawQuery), topK);
    }

    public SearchResult search(Query query, int topK) {
        return search(defaultSegments, query, topK);
    }

    public SearchResult search(List<? extends SearchableSegment> segments, String rawQuery, int topK) {
        return search(segments, parser.parse(rawQuery), topK);
    }

    public SearchResult search(List<? extends SearchableSegment> segments, Query query, int topK) {
        if (topK < 0) {
            throw new IllegalArgumentException("topK must be >= 0");
        }
        long startNanos = System.nanoTime();
        if (query == null || query instanceof Query.MatchNoneQuery || topK == 0 || segments == null || segments.isEmpty()) {
            return new SearchResult(List.of(), 0L, System.nanoTime() - startNanos);
        }

        CorpusStats corpusStats = computeCorpusStats(segments);
        if (corpusStats.liveDocCount() == 0) {
            return new SearchResult(List.of(), 0L, System.nanoTime() - startNanos);
        }

        Comparator<ScoredDoc> minHeapOrder = Comparator
                .comparingDouble(ScoredDoc::score)
                .thenComparing(ScoredDoc::externalDocId, Comparator.reverseOrder());

        PriorityQueue<ScoredDoc> minHeap = new PriorityQueue<>(Math.max(1, topK) + 1, minHeapOrder);
        long totalHits = 0L;

        try {
            for (SearchableSegment segment : segments) {
                if (segment.liveDocCount() == 0) {
                    continue;
                }
                Map<Integer, Double> segScores = evaluateSegment(query, segment, segments, corpusStats);
                for (Map.Entry<Integer, Double> entry : segScores.entrySet()) {
                    int localDocId = entry.getKey();
                    if (!segment.isLive(localDocId)) {
                        continue;
                    }
                    totalHits++;
                    StoredDocumentInfo info = segment.storedDocument(localDocId);
                    ScoredDoc candidate = new ScoredDoc(info.externalDocId(), entry.getValue(), info);
                    if (minHeap.size() < topK) {
                        minHeap.offer(candidate);
                    } else if (minHeapOrder.compare(candidate, minHeap.peek()) > 0) {
                        minHeap.poll();
                        minHeap.offer(candidate);
                    }
                }
            }
        } catch (IOException ex) {
            throw new UncheckedIOException("I/O error executing search query across segments", ex);
        }

        List<SearchHit> orderedHits = new ArrayList<>(minHeap.size());
        while (!minHeap.isEmpty()) {
            ScoredDoc polled = minHeap.poll();
            orderedHits.add(new SearchHit(
                    polled.externalDocId(),
                    polled.score(),
                    polled.info().title(),
                    polled.info().snippet()
            ));
        }
        Collections.reverse(orderedHits);
        return new SearchResult(orderedHits, totalHits, System.nanoTime() - startNanos);
    }

    private Map<Integer, Double> evaluateSegment(
            Query query,
            SearchableSegment segment,
            List<? extends SearchableSegment> allSegments,
            CorpusStats corpusStats
    ) throws IOException {
        if (query instanceof Query.MatchNoneQuery) {
            return Map.of();
        }
        if (query instanceof Query.TermQuery termQuery) {
            return evaluateTermQuery(termQuery, segment, allSegments, corpusStats);
        }
        if (query instanceof Query.PhraseQuery phraseQuery) {
            return evaluatePhraseQuery(phraseQuery, segment, allSegments, corpusStats);
        }
        if (query instanceof Query.BooleanQuery booleanQuery) {
            return evaluateBooleanQuery(booleanQuery, segment, allSegments, corpusStats);
        }
        return Map.of();
    }

    private Map<Integer, Double> evaluateTermQuery(
            Query.TermQuery termQuery,
            SearchableSegment segment,
            List<? extends SearchableSegment> allSegments,
            CorpusStats corpusStats
    ) throws IOException {
        Map<Integer, Double> scores = new HashMap<>();
        if (termQuery.field() != null) {
            accumulateTermField(termQuery.field(), termQuery.analyzedTerm(), segment, allSegments, corpusStats, scores);
        } else {
            for (IndexField field : IndexField.values()) {
                accumulateTermField(field, termQuery.analyzedTerm(), segment, allSegments, corpusStats, scores);
            }
        }
        return scores;
    }

    private void accumulateTermField(
            IndexField field,
            String term,
            SearchableSegment segment,
            List<? extends SearchableSegment> allSegments,
            CorpusStats corpusStats,
            Map<Integer, Double> scores
    ) throws IOException {
        Optional<PostingsCursor> cursorOpt = segment.liveCursor(field, term);
        if (cursorOpt.isEmpty()) {
            return;
        }
        PostingsCursor cursor = cursorOpt.get();
        int docCount = corpusStats.liveDocCount();
        double avgDl = corpusStats.avgLength(field);
        int globalDf = globalDocFreq(allSegments, field, term);

        int docId;
        while ((docId = cursor.nextDoc()) != PostingsCursor.NO_MORE_DOCS) {
            int dl = segment.docLength(field, docId);
            double fieldScore = similarity.score(cursor.termFreq(), dl, avgDl, docCount, globalDf) * field.defaultBoost();
            scores.merge(docId, fieldScore, Double::sum);
        }
    }

    private Map<Integer, Double> evaluatePhraseQuery(
            Query.PhraseQuery phraseQuery,
            SearchableSegment segment,
            List<? extends SearchableSegment> allSegments,
            CorpusStats corpusStats
    ) throws IOException {
        if (phraseQuery.terms().isEmpty()) {
            return Map.of();
        }
        Map<Integer, Double> scores = new HashMap<>();
        if (phraseQuery.field() != null) {
            accumulatePhraseField(phraseQuery.field(), phraseQuery.terms(), segment, allSegments, corpusStats, scores);
        } else {
            for (IndexField field : IndexField.values()) {
                accumulatePhraseField(field, phraseQuery.terms(), segment, allSegments, corpusStats, scores);
            }
        }
        return scores;
    }

    private void accumulatePhraseField(
            IndexField field,
            List<Query.PhraseQuery.PhraseTerm> phraseTerms,
            SearchableSegment segment,
            List<? extends SearchableSegment> allSegments,
            CorpusStats corpusStats,
            Map<Integer, Double> scores
    ) throws IOException {
        int m = phraseTerms.size();
        PostingsCursor[] cursors = new PostingsCursor[m];
        int[] expectedDeltas = new int[m];
        int docCount = corpusStats.liveDocCount();
        double avgDl = corpusStats.avgLength(field);
        double idfSum = 0.0;

        for (int i = 0; i < m; i++) {
            Query.PhraseQuery.PhraseTerm pt = phraseTerms.get(i);
            Optional<PostingsCursor> cursorOpt = segment.liveCursor(field, pt.analyzedTerm());
            if (cursorOpt.isEmpty()) {
                return;
            }
            cursors[i] = cursorOpt.get();
            expectedDeltas[i] = pt.relativePosition();
            idfSum += similarity.idf(docCount, globalDocFreq(allSegments, field, pt.analyzedTerm()));
        }

        int rarestIdx = 0;
        for (int i = 1; i < m; i++) {
            if (cursors[i].docFreq() < cursors[rarestIdx].docFreq()) {
                rarestIdx = i;
            }
        }

        PostingsCursor lead = cursors[rarestIdx];
        int candidateDoc = lead.nextDoc();
        while (candidateDoc != PostingsCursor.NO_MORE_DOCS) {
            boolean matched = true;
            for (int i = 0; i < m; i++) {
                int doc = cursors[i].docId();
                if (doc < candidateDoc) {
                    doc = cursors[i].advance(candidateDoc);
                }
                if (doc == PostingsCursor.NO_MORE_DOCS) {
                    return;
                }
                if (doc > candidateDoc) {
                    candidateDoc = doc;
                    matched = false;
                    break;
                }
            }
            if (matched) {
                int phraseCount = countPhraseMatchesInDoc(cursors, expectedDeltas);
                if (phraseCount > 0) {
                    int dl = segment.docLength(field, candidateDoc);
                    double fieldScore = similarity.scoreWithPrecomputedIdf(phraseCount, dl, avgDl, idfSum)
                            * field.defaultBoost();
                    scores.merge(candidateDoc, fieldScore, Double::sum);
                }
                candidateDoc = lead.nextDoc();
            }
        }
    }

    private static int countPhraseMatchesInDoc(PostingsCursor[] cursors, int[] relativeDeltas) {
        int m = cursors.length;
        int[] indices = new int[m];
        int[] tfs = new int[m];
        for (int i = 0; i < m; i++) {
            tfs[i] = cursors[i].termFreq();
        }

        int matches = 0;
        for (int i0 = 0; i0 < tfs[0]; i0++) {
            int p0 = cursors[0].positionAt(i0);
            boolean matchedAll = true;
            for (int k = 1; k < m; k++) {
                int targetPos = p0 + relativeDeltas[k];
                int idx = indices[k];
                int tf = tfs[k];
                while (idx < tf && cursors[k].positionAt(idx) < targetPos) {
                    idx++;
                }
                indices[k] = idx;
                if (idx >= tf) {
                    return matches;
                }
                if (cursors[k].positionAt(idx) != targetPos) {
                    matchedAll = false;
                    break;
                }
            }
            if (matchedAll) {
                matches++;
            }
        }
        return matches;
    }

    private Map<Integer, Double> evaluateBooleanQuery(
            Query.BooleanQuery booleanQuery,
            SearchableSegment segment,
            List<? extends SearchableSegment> allSegments,
            CorpusStats corpusStats
    ) throws IOException {
        List<Query> mustQueries = new ArrayList<>();
        List<Query> shouldQueries = new ArrayList<>();
        List<Query> mustNotQueries = new ArrayList<>();

        for (Query.BooleanQuery.BooleanClause clause : booleanQuery.clauses()) {
            switch (clause.occur()) {
                case MUST -> mustQueries.add(clause.query());
                case SHOULD -> shouldQueries.add(clause.query());
                case MUST_NOT -> mustNotQueries.add(clause.query());
            }
        }

        Map<Integer, Double> resultScores;
        if (!mustQueries.isEmpty()) {
            List<Map<Integer, Double>> mustEvaluated = new ArrayList<>(mustQueries.size());
            for (Query q : mustQueries) {
                Map<Integer, Double> sub = evaluateSegment(q, segment, allSegments, corpusStats);
                if (sub.isEmpty()) {
                    return Map.of();
                }
                mustEvaluated.add(sub);
            }
            mustEvaluated.sort(Comparator.comparingInt(Map::size));
            resultScores = new HashMap<>(mustEvaluated.get(0));
            for (int i = 1; i < mustEvaluated.size(); i++) {
                Map<Integer, Double> next = mustEvaluated.get(i);
                resultScores.entrySet().removeIf(entry -> !next.containsKey(entry.getKey()));
                for (Map.Entry<Integer, Double> entry : resultScores.entrySet()) {
                    entry.setValue(entry.getValue() + next.get(entry.getKey()));
                }
                if (resultScores.isEmpty()) {
                    return Map.of();
                }
            }
            for (Query should : shouldQueries) {
                Map<Integer, Double> shouldScores = evaluateSegment(should, segment, allSegments, corpusStats);
                for (Map.Entry<Integer, Double> entry : resultScores.entrySet()) {
                    Double boost = shouldScores.get(entry.getKey());
                    if (boost != null) {
                        entry.setValue(entry.getValue() + boost);
                    }
                }
            }
        } else if (!shouldQueries.isEmpty()) {
            resultScores = new HashMap<>();
            for (Query should : shouldQueries) {
                Map<Integer, Double> sub = evaluateSegment(should, segment, allSegments, corpusStats);
                for (Map.Entry<Integer, Double> entry : sub.entrySet()) {
                    resultScores.merge(entry.getKey(), entry.getValue(), Double::sum);
                }
            }
        } else if (!mustNotQueries.isEmpty()) {
            resultScores = new HashMap<>();
            int max = segment.maxDocIdExclusive();
            for (int id = 0; id < max; id++) {
                if (segment.isLive(id)) {
                    resultScores.put(id, 1.0);
                }
            }
        } else {
            return Map.of();
        }

        for (Query mustNot : mustNotQueries) {
            Map<Integer, Double> excluded = evaluateSegment(mustNot, segment, allSegments, corpusStats);
            resultScores.keySet().removeAll(excluded.keySet());
        }
        return resultScores;
    }

    private static CorpusStats computeCorpusStats(List<? extends SearchableSegment> segments) {
        int totalDocs = 0;
        Map<IndexField, Long> tokenSums = new EnumMap<>(IndexField.class);
        for (IndexField field : IndexField.values()) {
            tokenSums.put(field, 0L);
        }
        for (SearchableSegment segment : segments) {
            totalDocs += segment.liveDocCount();
            for (IndexField field : IndexField.values()) {
                tokenSums.merge(field, segment.fieldTokenSum(field), Long::sum);
            }
        }
        Map<IndexField, Double> avgLengths = new EnumMap<>(IndexField.class);
        for (IndexField field : IndexField.values()) {
            long sum = tokenSums.get(field);
            avgLengths.put(field, totalDocs == 0 ? 0.0 : (double) sum / totalDocs);
        }
        return new CorpusStats(totalDocs, avgLengths);
    }

    private static int globalDocFreq(List<? extends SearchableSegment> segments, IndexField field, String term) {
        int sum = 0;
        for (SearchableSegment segment : segments) {
            sum += segment.docFreq(field, term);
        }
        return sum;
    }

    private record CorpusStats(int liveDocCount, Map<IndexField, Double> avgLengths) {
        double avgLength(IndexField field) {
            return avgLengths.getOrDefault(field, 0.0);
        }
    }

    private record ScoredDoc(String externalDocId, double score, StoredDocumentInfo info) {
    }
}
