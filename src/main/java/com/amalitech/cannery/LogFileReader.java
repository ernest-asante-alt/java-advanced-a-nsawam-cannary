package com.amalitech.cannery;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Reads and validates shift log files into immutable {@link TallyResult} snapshots.
 */
public final class LogFileReader {

    private static final int EXPECTED_COLUMNS = 4;
    private static final int LINE_ID_INDEX = 0;
    private static final int RUN_ID_INDEX = 1;
    private static final int TYPE_INDEX = 2;
    private static final int CASES_INDEX = 3;

    private final ReaderOpener readerOpener;
    private final RecordParser recordParser;

    public LogFileReader(ReaderOpener readerOpener, RecordParser recordParser) {
        this.readerOpener = Objects.requireNonNull(readerOpener, "readerOpener must not be null");
        this.recordParser = Objects.requireNonNull(recordParser, "recordParser must not be null");
    }

    public TallyResult readFile(Path file) {
        List<ProductionRecord> records = new ArrayList<>();
        try (BufferedReader reader = readerOpener.open(file)) {
            String line;
            int lineNumber = 0;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                if (line.isBlank()) {
                    continue;
                }
                records.add(parseLineWithContext(file, lineNumber, line));
            }
        } catch (IOException e) {
            throw new LogProcessingException("Could not read shift log " + file, e);
        }
        return TallyResult.fromRecords(records);
    }

    public static ProductionRecord parseCsvLine(String line) {
        Objects.requireNonNull(line, "line must not be null");
        String[] parts = line.split(",", -1);
        if (parts.length != EXPECTED_COLUMNS) {
            throw new IllegalArgumentException(
                    "Expected " + EXPECTED_COLUMNS + " columns but found " + parts.length);
        }

        String lineId = parts[LINE_ID_INDEX].trim();
        String runId = parts[RUN_ID_INDEX].trim();
        String type = parts[TYPE_INDEX].trim();
        long cases = parseCases(parts[CASES_INDEX].trim());

        return switch (type) {
            case "STANDARD" -> new ProductionRecord.StandardRun(lineId, runId, cases);
            case "QUALITY_HOLD" -> new ProductionRecord.QualityHoldRun(lineId, runId, cases);
            default -> throw new IllegalArgumentException("Unknown run type: " + type);
        };
    }

    private ProductionRecord parseLineWithContext(Path file, int lineNumber, String line) {
        try {
            return recordParser.parse(line);
        } catch (RuntimeException e) {
            throw new LogProcessingException(
                    "Invalid record in " + file + " at line " + lineNumber, e);
        }
    }

    private static long parseCases(String rawCases) {
        try {
            return Long.parseLong(rawCases);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid case count: " + rawCases, e);
        }
    }

    /** Opens a buffered reader for a shift log path. */
    @FunctionalInterface
    public interface ReaderOpener {
        BufferedReader open(Path path) throws IOException;
    }

    /** Parses a single raw log line into a domain {@link ProductionRecord}. */
    @FunctionalInterface
    public interface RecordParser {
        ProductionRecord parse(String line);
    }

    /** Domain exception carrying file and line context when reading or parsing fails. */
    public static final class LogProcessingException extends RuntimeException {
        public LogProcessingException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
