package com.oozly.core.query;

import com.oozly.core.model.IndexField;

import java.util.List;
import java.util.Objects;

/**
 * Immutable query AST supporting single-term, positional phrase, and Boolean queries.
 */
public sealed interface Query permits
        Query.TermQuery,
        Query.PhraseQuery,
        Query.BooleanQuery,
        Query.MatchNoneQuery {

    record TermQuery(IndexField field, String analyzedTerm) implements Query {
        public TermQuery {
            Objects.requireNonNull(analyzedTerm, "analyzedTerm must not be null");
        }
    }

    record PhraseQuery(IndexField field, List<PhraseTerm> terms) implements Query {
        public PhraseQuery {
            terms = terms == null ? List.of() : List.copyOf(terms);
        }

        public record PhraseTerm(String analyzedTerm, int relativePosition) {
        }
    }

    record BooleanQuery(List<BooleanClause> clauses) implements Query {
        public BooleanQuery {
            clauses = clauses == null ? List.of() : List.copyOf(clauses);
        }

        public enum Occur {
            MUST,
            SHOULD,
            MUST_NOT
        }

        public record BooleanClause(Occur occur, Query query) {
            public BooleanClause {
                Objects.requireNonNull(occur, "occur must not be null");
                Objects.requireNonNull(query, "query must not be null");
            }
        }
    }

    record MatchNoneQuery() implements Query {
        public static final MatchNoneQuery INSTANCE = new MatchNoneQuery();
    }
}
