package com.oozly.core.index;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Stores unique normalized terms for a field along with corpus-level frequencies and postings lists.
 *
 * <p>Exact lookup: O(1) amortized via HashMap.
 * Sorted enumeration / prefix scan: O(V log V) snapshot sort + O(log V) binary search.
 * Space complexity: O(V) term entries.
 */
public final class TermDictionary {

    private final Map<String, PostingsList> entries = new HashMap<>();

    public PostingsList getOrCreate(String term) {
        return entries.computeIfAbsent(term, ignored -> new PostingsList());
    }

    public Optional<PostingsList> lookup(String term) {
        return Optional.ofNullable(entries.get(term));
    }

    public int docFreq(String term) {
        PostingsList list = entries.get(term);
        return list == null ? 0 : list.docFreq();
    }

    public long totalTermFreq(String term) {
        PostingsList list = entries.get(term);
        return list == null ? 0L : list.totalTermFreq();
    }

    public int vocabularySize() {
        return entries.size();
    }

    public List<String> sortedTerms() {
        List<String> terms = new ArrayList<>(entries.keySet());
        Collections.sort(terms);
        return terms;
    }

    public List<String> termsWithPrefix(String prefix) {
        if (prefix == null || prefix.isEmpty()) {
            return sortedTerms();
        }
        List<String> sorted = sortedTerms();
        int idx = Collections.binarySearch(sorted, prefix);
        int start = idx >= 0 ? idx : -idx - 1;
        List<String> matches = new ArrayList<>();
        for (int i = start; i < sorted.size(); i++) {
            String candidate = sorted.get(i);
            if (!candidate.startsWith(prefix)) {
                break;
            }
            matches.add(candidate);
        }
        return matches;
    }

    public void trimToSize() {
        for (PostingsList list : entries.values()) {
            list.trimToSize();
        }
    }
}
