package com.oozly.core.ranking;

import java.util.Comparator;
import java.util.List;
import java.util.OptionalInt;
import java.util.PriorityQueue;

/**
 * Computes minimum token window span covering one occurrence from each sorted term position list.
 * Complexity: O(P log M) time and O(M) heap space where P is total positions and M is term count.
 */
public final class PositionWindowFinder {

    private PositionWindowFinder() {
    }

    public static OptionalInt findMinimumSpan(List<int[]> sortedPositionLists) {
        if (sortedPositionLists == null || sortedPositionLists.size() < 2) {
            return OptionalInt.empty();
        }
        for (int[] arr : sortedPositionLists) {
            if (arr == null || arr.length == 0) {
                return OptionalInt.empty();
            }
        }

        PriorityQueue<Cursor> minHeap = new PriorityQueue<>(
                sortedPositionLists.size(), Comparator.comparingInt(Cursor::currentPos));

        int currentMax = Integer.MIN_VALUE;
        for (int i = 0; i < sortedPositionLists.size(); i++) {
            int[] positions = sortedPositionLists.get(i);
            int first = positions[0];
            currentMax = Math.max(currentMax, first);
            minHeap.offer(new Cursor(positions, 0));
        }

        int minSpan = Integer.MAX_VALUE;
        while (minHeap.size() == sortedPositionLists.size()) {
            Cursor smallest = minHeap.poll();
            int span = currentMax - smallest.currentPos() + 1;
            if (span < minSpan) {
                minSpan = span;
                if (minSpan == sortedPositionLists.size()) {
                    return OptionalInt.of(minSpan);
                }
            }
            int nextIndex = smallest.index() + 1;
            if (nextIndex >= smallest.positions().length) {
                break;
            }
            int nextVal = smallest.positions()[nextIndex];
            currentMax = Math.max(currentMax, nextVal);
            minHeap.offer(new Cursor(smallest.positions(), nextIndex));
        }
        return minSpan == Integer.MAX_VALUE ? OptionalInt.empty() : OptionalInt.of(minSpan);
    }

    private record Cursor(int[] positions, int index) {
        int currentPos() {
            return positions[index];
        }
    }
}
