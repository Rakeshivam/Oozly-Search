package com.oozly.core.storage.segment;

import com.oozly.core.index.PostingsCursor;
import com.oozly.core.index.PostingsList;
import com.oozly.core.model.IndexField;
import com.oozly.core.model.SearchDocument;
import com.oozly.core.storage.codec.PostingsCompressionMode;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

/**
 * Merges multiple immutable segments into a single compacted segment, expunging tombstoned
 * documents and reassigning contiguous local document IDs.
 */
public final class SegmentMerger {

    private SegmentMerger() {
    }

    public static SegmentMetadata merge(
            List<MergeSource> sources,
            Path stagingDir,
            String mergedSegmentId,
            PostingsCompressionMode compressionMode,
            long createdAtEpochMillis
    ) throws IOException {
        if (sources == null || sources.isEmpty()) {
            throw new IllegalArgumentException("SegmentMerger requires at least 1 source segment");
        }

        int sourceCount = sources.size();
        int[][] docIdMaps = new int[sourceCount][];
        List<SearchDocument> mergedDocs = new ArrayList<>();
        Map<IndexField, List<Integer>> lensLists = new EnumMap<>(IndexField.class);
        for (IndexField field : IndexField.values()) {
            lensLists.put(field, new ArrayList<>());
        }

        int nextMergedLocalId = 0;
        for (int s = 0; s < sourceCount; s++) {
            MergeSource src = sources.get(s);
            SegmentReader reader = src.reader();
            BitSet deleted = src.deletedLocalDocs();
            int segDocs = reader.docCount();
            docIdMaps[s] = new int[segDocs];

            for (int oldId = 0; oldId < segDocs; oldId++) {
                if (deleted != null && deleted.get(oldId)) {
                    docIdMaps[s][oldId] = -1;
                    continue;
                }
                docIdMaps[s][oldId] = nextMergedLocalId++;
                mergedDocs.add(reader.readStoredDocument(oldId));
                for (IndexField field : IndexField.values()) {
                    lensLists.get(field).add(reader.docLength(field, oldId));
                }
            }
        }

        Map<IndexField, int[]> fieldLengths = new EnumMap<>(IndexField.class);
        for (IndexField field : IndexField.values()) {
            int[] arr = new int[nextMergedLocalId];
            List<Integer> srcList = lensLists.get(field);
            for (int i = 0; i < nextMergedLocalId; i++) {
                arr[i] = srcList.get(i);
            }
            fieldLengths.put(field, arr);
        }

        Map<IndexField, List<SegmentWriter.TermPostings>> mergedFieldTerms = new EnumMap<>(IndexField.class);
        for (IndexField field : IndexField.values()) {
            TreeSet<String> allSortedTerms = new TreeSet<>();
            for (MergeSource src : sources) {
                allSortedTerms.addAll(src.reader().sortedTerms(field));
            }

            List<SegmentWriter.TermPostings> mergedTerms = new ArrayList<>();
            for (String term : allSortedTerms) {
                PostingsList mergedPostings = new PostingsList();
                for (int s = 0; s < sourceCount; s++) {
                    MergeSource src = sources.get(s);
                    Optional<PostingsCursor> cursorOpt = src.reader().postingsCursor(field, term, src.deletedLocalDocs());
                    if (cursorOpt.isEmpty()) {
                        continue;
                    }
                    PostingsCursor cursor = cursorOpt.get();
                    int oldId;
                    while ((oldId = cursor.nextDoc()) != PostingsCursor.NO_MORE_DOCS) {
                        int mappedId = docIdMaps[s][oldId];
                        if (mappedId >= 0) {
                            mergedPostings.append(mappedId, cursor.copyPositions(), cursor.termFreq());
                        }
                    }
                }
                if (mergedPostings.docFreq() > 0) {
                    mergedTerms.add(new SegmentWriter.TermPostings(term, mergedPostings));
                }
            }
            mergedFieldTerms.put(field, mergedTerms);
        }

        return SegmentWriter.writeSegmentFiles(
                stagingDir,
                mergedSegmentId,
                mergedDocs,
                fieldLengths,
                mergedFieldTerms,
                compressionMode,
                createdAtEpochMillis
        );
    }

    public record MergeSource(SegmentReader reader, BitSet deletedLocalDocs) {
    }
}
