package com.oozly.core.index;

import com.oozly.core.model.IndexField;
import com.oozly.core.model.SearchDocument;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class InMemorySearchIndexTest {

    @Test
    void shouldBeDeterministicAcrossIdenticalCorpusRunsAndTrackLengthStats() {
        InMemorySearchIndex idx1 = new InMemorySearchIndex();
        InMemorySearchIndex idx2 = new InMemorySearchIndex();

        var docs = java.util.List.of(
                new SearchDocument("d1", "Distributed Search", "Inverted index postings and ranking"),
                new SearchDocument("d2", "Web Crawler", "Crawler politeness and robots compliance"),
                new SearchDocument("d3", "", "the and of") // empty title and stopword-only body
        );

        idx1.indexAll(docs);
        idx2.indexAll(docs);

        assertThat(idx1.liveDocCount()).isEqualTo(3);
        assertThat(idx1.fieldIndex(IndexField.BODY).termDictionary().sortedTerms())
                .isEqualTo(idx2.fieldIndex(IndexField.BODY).termDictionary().sortedTerms());
        assertThat(idx1.fieldIndex(IndexField.BODY).lengthStats().averageLength())
                .isEqualTo(idx2.fieldIndex(IndexField.BODY).lengthStats().averageLength());
        assertThat(idx1.fieldIndex(IndexField.TITLE).lengthStats().lengthOf(2)).isZero();
        assertThat(idx1.fieldIndex(IndexField.BODY).lengthStats().lengthOf(2)).isZero();
    }

    @Test
    void shouldSupportPositionalPostingsAndAdvanceSeek() {
        PostingsList postings = new PostingsList();
        postings.append(2, new int[]{1, 7}, 2);
        postings.append(5, new int[]{4}, 1);
        postings.append(18, new int[]{0, 9, 25}, 3);
        postings.append(42, new int[]{3}, 1);

        PostingsCursor cursor = postings.cursor();
        assertThat(cursor.advance(6)).isEqualTo(18);
        assertThat(cursor.termFreq()).isEqualTo(3);
        assertThat(cursor.copyPositions()).containsExactly(0, 9, 25);
        assertThat(cursor.advance(42)).isEqualTo(42);
        assertThat(cursor.nextDoc()).isEqualTo(PostingsCursor.NO_MORE_DOCS);
    }

    @Test
    void shouldReplaceDuplicateExternalDocIdWithoutLeakingStaleContent() {
        InMemorySearchIndex index = new InMemorySearchIndex();
        index.indexDocument(new SearchDocument("doc-1", "Legacy Title", "obsolete legacy content"));
        index.indexDocument(new SearchDocument("doc-1", "Modern Title", "modern oozly engine"));

        assertThat(index.liveDocCount()).isEqualTo(1);
        assertThat(index.liveCursor(IndexField.BODY, "obsolete").get().nextDoc())
                .isEqualTo(PostingsCursor.NO_MORE_DOCS);
        assertThat(index.liveCursor(IndexField.BODY, "modern").get().nextDoc())
                .isEqualTo(1);
    }
}
