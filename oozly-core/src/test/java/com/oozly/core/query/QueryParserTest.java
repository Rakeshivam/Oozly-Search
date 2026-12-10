package com.oozly.core.query;

import com.oozly.core.model.IndexField;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QueryParserTest {

    private final QueryParser parser = new QueryParser();

    @Test
    void shouldParseTermFieldPhraseAndBooleanQueries() {
        Query simple = parser.parse("Crawlers");
        assertThat(simple).isEqualTo(new Query.TermQuery(null, "crawler"));

        Query fieldPhrase = parser.parse("title:\"state of the art\"");
        assertThat(fieldPhrase).isInstanceOf(Query.PhraseQuery.class);
        Query.PhraseQuery pq = (Query.PhraseQuery) fieldPhrase;
        assertThat(pq.field()).isEqualTo(IndexField.TITLE);
        assertThat(pq.terms()).containsExactly(
                new Query.PhraseQuery.PhraseTerm("state", 0),
                new Query.PhraseQuery.PhraseTerm("art", 3)
        );

        Query bool = parser.parse("java AND (search OR index) NOT lucene");
        assertThat(bool).isInstanceOf(Query.BooleanQuery.class);
    }

    @Test
    void shouldHandleEmptyOrStopwordOnlyQueryAndRejectMalformedSyntax() {
        assertThat(parser.parse("the and of")).isEqualTo(Query.MatchNoneQuery.INSTANCE);
        assertThat(parser.parse("   ")).isEqualTo(Query.MatchNoneQuery.INSTANCE);

        assertThatThrownBy(() -> parser.parse("\"unterminated phrase"))
                .isInstanceOf(QueryParseException.class);
        assertThatThrownBy(() -> parser.parse("java AND"))
                .isInstanceOf(QueryParseException.class);
        assertThatThrownBy(() -> parser.parse("unknown:term"))
                .isInstanceOf(QueryParseException.class);
    }
}
