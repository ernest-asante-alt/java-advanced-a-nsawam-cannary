package com.amalitech.cannery;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Immutable snapshot of tallied production cases and quality-hold warnings.
 */
public record TallyResult(Map<String, Long> totalsByLine, long heldCases, Set<String> warnings) {

    public TallyResult {
        totalsByLine = Map.copyOf(totalsByLine);
        warnings = Set.copyOf(warnings);
    }

    public static TallyResult empty() {
        return new TallyResult(Map.of(), 0L, Set.of());
    }

    public static TallyResult fromRecords(List<ProductionRecord> records) {
        Map<String, Long> totals = new HashMap<>();
        long held = 0L;
        Set<String> notes = new HashSet<>();

        for (ProductionRecord record : records) {
            switch (record) {
                case ProductionRecord.StandardRun standard ->
                        totals.merge(standard.lineId(), standard.cases(), Long::sum);
                case ProductionRecord.QualityHoldRun qualityHold -> {
                    held += qualityHold.cases();
                    notes.add(formatHeldWarning(qualityHold));
                }
            }
        }

        return new TallyResult(totals, held, notes);
    }

    public TallyResult merge(TallyResult other) {
        Map<String, Long> mergedTotals = new HashMap<>(totalsByLine);
        other.totalsByLine.forEach((line, count) -> mergedTotals.merge(line, count, Long::sum));

        Set<String> mergedWarnings = new HashSet<>(warnings);
        mergedWarnings.addAll(other.warnings);

        return new TallyResult(mergedTotals, heldCases + other.heldCases, mergedWarnings);
    }

    public long grandShippableTotal() {
        return totalsByLine.values().stream()
                .mapToLong(Long::longValue)
                .sum();
    }

    private static String formatHeldWarning(ProductionRecord.QualityHoldRun qualityHold) {
        return "Held: " + qualityHold.cases()
                + " cases on " + qualityHold.lineId()
                + ", run " + qualityHold.runId();
    }
}
