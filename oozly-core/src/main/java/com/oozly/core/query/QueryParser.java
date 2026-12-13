package com.oozly.core.query;

import com.oozly.core.analysis.AnalyzedToken;
import com.oozly.core.analysis.StandardAnalyzer;
import com.oozly.core.analysis.TextAnalyzer;
import com.oozly.core.model.IndexField;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Recursive-descent parser for term, field-qualified, phrase ("..."), and Boolean (AND, OR, NOT, parentheses) queries.
 * Time complexity: O(C) where C is query character length.
 */
public final class QueryParser {

    private final TextAnalyzer analyzer;

    public QueryParser() {
        this(StandardAnalyzer.defaultAnalyzer());
    }

    public QueryParser(TextAnalyzer analyzer) {
        this.analyzer = Objects.requireNonNull(analyzer, "analyzer must not be null");
    }

    public Query parse(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return Query.MatchNoneQuery.INSTANCE;
        }
        List<LexToken> tokens = lex(rawQuery);
        if (tokens.isEmpty()) {
            return Query.MatchNoneQuery.INSTANCE;
        }
        ParserCursor cursor = new ParserCursor(tokens, analyzer);
        Query parsed = cursor.parseOrExpr();
        if (cursor.hasNext()) {
            LexToken extra = cursor.peek();
            throw new QueryParseException("Unexpected token '" + extra.text() + "'", extra.offset());
        }
        return parsed;
    }

    private static List<LexToken> lex(String input) {
        List<LexToken> tokens = new ArrayList<>();
        int i = 0;
        int len = input.length();

        while (i < len) {
            char c = input.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '(') {
                tokens.add(new LexToken(TokenKind.LPAREN, "(", i));
                i++;
                continue;
            }
            if (c == ')') {
                tokens.add(new LexToken(TokenKind.RPAREN, ")", i));
                i++;
                continue;
            }
            if (c == ':') {
                tokens.add(new LexToken(TokenKind.COLON, ":", i));
                i++;
                continue;
            }
            if (c == '"') {
                int start = i;
                i++;
                StringBuilder phrase = new StringBuilder();
                boolean closed = false;
                while (i < len) {
                    char pc = input.charAt(i);
                    if (pc == '"') {
                        closed = true;
                        i++;
                        break;
                    }
                    phrase.append(pc);
                    i++;
                }
                if (!closed) {
                    throw new QueryParseException("Unterminated phrase quote", start);
                }
                tokens.add(new LexToken(TokenKind.PHRASE, phrase.toString(), start));
                continue;
            }

            int start = i;
            StringBuilder word = new StringBuilder();
            while (i < len) {
                char wc = input.charAt(i);
                if (Character.isWhitespace(wc) || wc == '(' || wc == ')' || wc == ':' || wc == '"') {
                    break;
                }
                word.append(wc);
                i++;
            }
            String text = word.toString();
            TokenKind kind = switch (text) {
                case "AND" -> TokenKind.AND;
                case "OR" -> TokenKind.OR;
                case "NOT" -> TokenKind.NOT;
                default -> TokenKind.WORD;
            };
            tokens.add(new LexToken(kind, text, start));
        }
        return tokens;
    }

    private enum TokenKind {
        WORD, PHRASE, AND, OR, NOT, LPAREN, RPAREN, COLON
    }

    private record LexToken(TokenKind kind, String text, int offset) {
    }

    private static final class ParserCursor {

        private final List<LexToken> tokens;
        private final TextAnalyzer analyzer;
        private int pos = 0;

        private ParserCursor(List<LexToken> tokens, TextAnalyzer analyzer) {
            this.tokens = tokens;
            this.analyzer = analyzer;
        }

        private boolean hasNext() {
            return pos < tokens.size();
        }

        private LexToken peek() {
            return tokens.get(pos);
        }

        private LexToken consume() {
            return tokens.get(pos++);
        }

        private Query parseOrExpr() {
            List<Query> branches = new ArrayList<>();
            Query first = parseAndExpr();
            if (first != Query.MatchNoneQuery.INSTANCE) {
                branches.add(first);
            }
            while (hasNext() && peek().kind() == TokenKind.OR) {
                LexToken orTok = consume();
                if (!hasNext() || peek().kind() == TokenKind.RPAREN) {
                    throw new QueryParseException("Expected expression after OR", orTok.offset());
                }
                Query branch = parseAndExpr();
                if (branch != Query.MatchNoneQuery.INSTANCE) {
                    branches.add(branch);
                }
            }
            if (branches.isEmpty()) {
                return Query.MatchNoneQuery.INSTANCE;
            }
            if (branches.size() == 1) {
                return branches.get(0);
            }
            List<Query.BooleanQuery.BooleanClause> clauses = branches.stream()
                    .map(q -> new Query.BooleanQuery.BooleanClause(Query.BooleanQuery.Occur.SHOULD, q))
                    .toList();
            return new Query.BooleanQuery(clauses);
        }

        private Query parseAndExpr() {
            List<Query.BooleanQuery.BooleanClause> clauses = new ArrayList<>();
            ClauseEntry first = parseClauseEntry(false);
            if (first.query() != Query.MatchNoneQuery.INSTANCE) {
                clauses.add(new Query.BooleanQuery.BooleanClause(first.occur(), first.query()));
            }

            boolean sawExplicitAnd = false;
            boolean sawImplicitTerm = false;

            while (hasNext()) {
                TokenKind next = peek().kind();
                if (next == TokenKind.OR || next == TokenKind.RPAREN) {
                    break;
                }
                if (next == TokenKind.AND) {
                    LexToken andTok = consume();
                    if (!hasNext() || peek().kind() == TokenKind.RPAREN || peek().kind() == TokenKind.OR) {
                        throw new QueryParseException("Expected expression after AND", andTok.offset());
                    }
                    sawExplicitAnd = true;
                    // Upgrade previous leading SHOULD term to MUST when explicit AND connects them.
                    if (!sawImplicitTerm && clauses.size() == 1
                            && clauses.get(0).occur() == Query.BooleanQuery.Occur.SHOULD) {
                        Query prev = clauses.get(0).query();
                        clauses.set(0, new Query.BooleanQuery.BooleanClause(Query.BooleanQuery.Occur.MUST, prev));
                    }
                    ClauseEntry rhs = parseClauseEntry(true);
                    if (rhs.query() != Query.MatchNoneQuery.INSTANCE) {
                        clauses.add(new Query.BooleanQuery.BooleanClause(rhs.occur(), rhs.query()));
                    }
                } else {
                    sawImplicitTerm = true;
                    ClauseEntry rhs = parseClauseEntry(false);
                    if (rhs.query() != Query.MatchNoneQuery.INSTANCE) {
                        clauses.add(new Query.BooleanQuery.BooleanClause(rhs.occur(), rhs.query()));
                    }
                }
            }

            if (clauses.isEmpty()) {
                return Query.MatchNoneQuery.INSTANCE;
            }
            if (clauses.size() == 1 && clauses.get(0).occur() != Query.BooleanQuery.Occur.MUST_NOT) {
                return clauses.get(0).query();
            }
            if (!sawExplicitAnd && clauses.stream().anyMatch(c -> c.occur() == Query.BooleanQuery.Occur.MUST_NOT)
                    && clauses.stream().noneMatch(c -> c.occur() == Query.BooleanQuery.Occur.MUST)) {
                // Keep implicit positive clauses as SHOULD alongside MUST_NOT exclusions.
                return new Query.BooleanQuery(clauses);
            }
            return new Query.BooleanQuery(clauses);
        }

        private ClauseEntry parseClauseEntry(boolean requiredByAnd) {
            if (hasNext() && peek().kind() == TokenKind.NOT) {
                LexToken notTok = consume();
                if (!hasNext() || peek().kind() == TokenKind.RPAREN || peek().kind() == TokenKind.OR || peek().kind() == TokenKind.AND) {
                    throw new QueryParseException("Expected expression after NOT", notTok.offset());
                }
                return new ClauseEntry(Query.BooleanQuery.Occur.MUST_NOT, parsePrimary());
            }
            Query primary = parsePrimary();
            Query.BooleanQuery.Occur occur = requiredByAnd
                    ? Query.BooleanQuery.Occur.MUST
                    : Query.BooleanQuery.Occur.SHOULD;
            return new ClauseEntry(occur, primary);
        }

        private Query parsePrimary() {
            if (!hasNext()) {
                throw new QueryParseException("Unexpected end of query", 0);
            }
            LexToken token = peek();
            if (token.kind() == TokenKind.LPAREN) {
                LexToken open = consume();
                if (hasNext() && peek().kind() == TokenKind.RPAREN) {
                    throw new QueryParseException("Empty parentheses", open.offset());
                }
                Query inner = parseOrExpr();
                if (!hasNext() || peek().kind() != TokenKind.RPAREN) {
                    throw new QueryParseException("Missing closing ')'", open.offset());
                }
                consume();
                return inner;
            }

            if (token.kind() == TokenKind.AND || token.kind() == TokenKind.OR || token.kind() == TokenKind.RPAREN || token.kind() == TokenKind.COLON) {
                throw new QueryParseException("Unexpected operator '" + token.text() + "'", token.offset());
            }

            IndexField targetField = null;
            if (token.kind() == TokenKind.WORD && pos + 1 < tokens.size()
                    && tokens.get(pos + 1).kind() == TokenKind.COLON) {
                LexToken fieldTok = consume();
                consume(); // colon
                try {
                    targetField = IndexField.fromName(fieldTok.text());
                } catch (IllegalArgumentException ex) {
                    throw new QueryParseException("Unknown field '" + fieldTok.text() + "'", fieldTok.offset());
                }
                if (!hasNext()) {
                    throw new QueryParseException("Expected term or phrase after '" + fieldTok.text() + ":'", fieldTok.offset());
                }
                token = peek();
            }

            if (token.kind() == TokenKind.PHRASE) {
                consume();
                return buildPhraseQuery(targetField, token.text());
            }
            if (token.kind() == TokenKind.WORD) {
                consume();
                return buildTermOrMultiTermQuery(targetField, token.text());
            }
            throw new QueryParseException("Expected term or phrase", token.offset());
        }

        private Query buildTermOrMultiTermQuery(IndexField field, String text) {
            IndexField analysisField = field != null ? field : IndexField.BODY;
            List<AnalyzedToken> analyzed = analyzer.analyze(analysisField, text);
            if (analyzed.isEmpty()) {
                return Query.MatchNoneQuery.INSTANCE;
            }
            if (analyzed.size() == 1) {
                return new Query.TermQuery(field, analyzed.get(0).term());
            }
            // Tokens split by punctuation (e.g., "foo-bar") require adjacent phrase or conjunction.
            int basePos = analyzed.get(0).position();
            List<Query.PhraseQuery.PhraseTerm> terms = analyzed.stream()
                    .map(t -> new Query.PhraseQuery.PhraseTerm(t.term(), t.position() - basePos))
                    .toList();
            return new Query.PhraseQuery(field, terms);
        }

        private Query buildPhraseQuery(IndexField field, String phraseText) {
            IndexField analysisField = field != null ? field : IndexField.BODY;
            List<AnalyzedToken> analyzed = analyzer.analyze(analysisField, phraseText);
            if (analyzed.isEmpty()) {
                return Query.MatchNoneQuery.INSTANCE;
            }
            if (analyzed.size() == 1) {
                return new Query.TermQuery(field, analyzed.get(0).term());
            }
            int basePos = analyzed.get(0).position();
            List<Query.PhraseQuery.PhraseTerm> phraseTerms = analyzed.stream()
                    .map(t -> new Query.PhraseQuery.PhraseTerm(t.term(), t.position() - basePos))
                    .toList();
            return new Query.PhraseQuery(field, phraseTerms);
        }

        private record ClauseEntry(Query.BooleanQuery.Occur occur, Query query) {
        }
    }
}
