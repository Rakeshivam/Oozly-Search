package com.oozly.core.search;

import com.oozly.core.index.InMemorySearchIndex;
import com.oozly.core.model.SearchDocument;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class QueryExecutorAndBM25Test {

    @Test
    void shouldRankTitleMatchAndHigherTfAboveLongDilutedBodyMatch() {
        InMemorySearchIndex index = new InMemorySearchIndex();
        index.indexDocument(new SearchDocument(
                "d-long-diluted",
                "General Programming Notes",
                "alpha beta gamma delta epsilon zeta eta theta iota kappa lambda mu nu xi omicron search"
        ));
        index.indexDocument(new SearchDocument(
                "d-body-focused",
                "Backend Systems",
                "search architecture and search postings"
        ));
        index.indexDocument(new SearchDocument(
                "d-title-match",
                "Search Architecture",
                "search postings and bm25 ranking"
        ));

        QueryExecutor executor = new QueryExecutor(index);
        SearchResult result = executor.search("search", 10);

        assertThat(result.totalHits()).isEqualTo(3);
        assertThat(result.hits()).extracting(SearchHit::docId)
                .containsExactly("d-title-match", "d-body-focused", "d-long-diluted");
    }

    @Test
    void shouldMatchExactPhrasesAndRespectStopwordGaps() {
        InMemorySearchIndex index = new InMemorySearchIndex();
        index.indexDocument(new SearchDocument("d-exact", "Guide", "Building a state of the art engine"));
        index.indexDocument(new SearchDocument("d-reversed", "Guide", "Building an art state engine"));
        index.indexDocument(new SearchDocument("d-gap", "Guide", "state alpha beta gamma art"));

        QueryExecutor executor = new QueryExecutor(index);

        SearchResult phraseMatch = executor.search("\"state of the art\"", 10);
        assertThat(phraseMatch.hits()).extracting(SearchHit::docId).containsExactly("d-exact");

        SearchResult adjacentWithoutStopwords = executor.search("\"state art\"", 10);
        assertThat(adjacentWithoutStopwords.hits()).isEmpty();
    }

    @Test
    void shouldEvaluateBooleanAndOrNotAndPureNotQueries() {
        InMemorySearchIndex index = new InMemorySearchIndex();
        index.indexDocument(new SearchDocument("d1", "Java Search", "inverted index in java without solr"));
        index.indexDocument(new SearchDocument("d2", "Java Legacy", "legacy java lucene notes"));
        index.indexDocument(new SearchDocument("d3", "Python Notes", "distributed queue notes"));

        QueryExecutor executor = new QueryExecutor(index);

        assertThat(executor.search("java AND (index OR legacy) NOT lucene", 10).hits())
                .extracting(SearchHit::docId)
                .containsExactly("d1");

        assertThat(executor.search("NOT lucene", 10).hits())
                .extracting(SearchHit::docId)
                .containsExactlyInAnyOrder("d1", "d3");
    }
}
