package com.processing.apitests.support;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/** Deterministic greedy covering array: all four value pairs for every pair of binary factors. */
public final class Pairwise {
    private Pairwise() { }

    public static Stream<Integer> binaryRows(int factors) {
        Set<String> uncovered = new HashSet<>();
        for (int row = 0; row < (1 << factors); row++) { uncovered.addAll(pairs(row, factors)); }
        List<Integer> rows = new ArrayList<>();
        while (!uncovered.isEmpty()) {
            int best = -1;
            long bestScore = 0;
            for (int row = 0; row < (1 << factors); row++) {
                long score = pairs(row, factors).stream().filter(uncovered::contains).count();
                if (score > bestScore) { best = row; bestScore = score; }
            }
            if (best < 0) { throw new IllegalStateException("Uncovered parameter pairs: " + uncovered); }
            rows.add(best);
            uncovered.removeAll(pairs(best, factors));
        }
        return rows.stream();
    }

    private static Set<String> pairs(int row, int factors) {
        Set<String> result = new HashSet<>();
        for (int first = 0; first < factors; first++) {
            for (int second = first + 1; second < factors; second++) {
                result.add(first + ":" + ((row >> first) & 1) + "/" + second + ":" + ((row >> second) & 1));
            }
        }
        return result;
    }
}
