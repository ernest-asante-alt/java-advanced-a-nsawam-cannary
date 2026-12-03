package com.amalitech.cannery;

/**
 * Represents a single production run entry from a shift log.
 * Sealed so adding a new run type forces compile-time updates at every switch.
 */
public sealed interface ProductionRecord
        permits ProductionRecord.StandardRun, ProductionRecord.QualityHoldRun {

    String lineId();

    String runId();

    long cases();

    /** A standard shippable production run. */
    record StandardRun(String lineId, String runId, long cases) implements ProductionRecord {
        public StandardRun {
            validateCommonFields(lineId, runId, cases);
        }
    }

    /** A quality-hold production run whose cases cannot be shipped yet. */
    record QualityHoldRun(String lineId, String runId, long cases) implements ProductionRecord {
        public QualityHoldRun {
            validateCommonFields(lineId, runId, cases);
        }
    }

    private static void validateCommonFields(String lineId, String runId, long cases) {
        if (lineId == null || lineId.isBlank()) {
            throw new IllegalArgumentException("Production line ID must not be blank");
        }
        if (runId == null || runId.isBlank()) {
            throw new IllegalArgumentException("Run ID must not be blank");
        }
        if (cases < 0) {
            throw new IllegalArgumentException("Case count must not be negative: " + cases);
        }
    }
}
