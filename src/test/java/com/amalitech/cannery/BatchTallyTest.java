package com.amalitech.cannery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.amalitech.cannery.LogFileReader.LogProcessingException;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BatchTallyTest {

    @Test
    void parsesStandardRunLine() {
        ProductionRecord record = LogFileReader.parseCsvLine("LINE_A,LINE_A-S1-1,STANDARD,120");
        assertEquals(new ProductionRecord.StandardRun("LINE_A", "LINE_A-S1-1", 120L), record);
    }

    @Test
    void parsesQualityHoldRunLine() {
        ProductionRecord record = LogFileReader.parseCsvLine("LINE_B,LINE_B-S2-5,QUALITY_HOLD,45");
        assertEquals(new ProductionRecord.QualityHoldRun("LINE_B", "LINE_B-S2-5", 45L), record);
    }

    @Test
    void rejectsBlankLineId() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new ProductionRecord.StandardRun("  ", "RUN-1", 10L));
    }

    @Test
    void rejectsNullLineId() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new ProductionRecord.StandardRun(null, "RUN-1", 10L));
    }

    @Test
    void rejectsBlankRunId() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new ProductionRecord.QualityHoldRun("LINE_A", "", 10L));
    }

    @Test
    void rejectsNullRunId() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new ProductionRecord.QualityHoldRun("LINE_A", null, 10L));
    }

    @Test
    void rejectsNegativeCaseCount() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new ProductionRecord.StandardRun("LINE_A", "RUN-1", -1L));
    }

    @Test
    void rejectsWrongColumnCount() {
        assertThrows(
                IllegalArgumentException.class,
                () -> LogFileReader.parseCsvLine("LINE_A,RUN-1,STANDARD"));
    }

    @Test
    void rejectsNonNumericCaseCount() {
        assertThrows(
                IllegalArgumentException.class,
                () -> LogFileReader.parseCsvLine("LINE_A,RUN-1,STANDARD,abc"));
    }

    @Test
    void ignoresBlankLinesWhenReadingFile() {
        LogFileReader reader = new LogFileReader(
                path -> new BufferedReader(new StringReader(
                        "\nLINE_A,R1,STANDARD,50\n   \nLINE_A,R2,QUALITY_HOLD,10\n")),
                LogFileReader::parseCsvLine);

        TallyResult result = reader.readFile(Path.of("shift.log"));

        assertEquals(Map.of("LINE_A", 50L), result.totalsByLine());
        assertEquals(10L, result.heldCases());
        assertEquals(Set.of("Held: 10 cases on LINE_A, run R2"), result.warnings());
    }

    @Test
    void returnsEmptyTallyForEmptyFactory() {
        TallyResult empty = TallyResult.empty();

        assertEquals(Map.of(), empty.totalsByLine());
        assertEquals(0L, empty.heldCases());
        assertEquals(Set.of(), empty.warnings());
        assertEquals(0L, empty.grandShippableTotal());
    }

    @Test
    void talliesAndDeduplicatesHeldRunWarnings() {
        List<ProductionRecord> records = List.of(
                new ProductionRecord.StandardRun("LINE_A", "R1", 100L),
                new ProductionRecord.StandardRun("LINE_A", "R2", 50L),
                new ProductionRecord.QualityHoldRun("LINE_B", "R3", 30L),
                new ProductionRecord.QualityHoldRun("LINE_B", "R3", 30L));

        TallyResult result = TallyResult.fromRecords(records);

        assertEquals(Map.of("LINE_A", 150L), result.totalsByLine());
        assertEquals(60L, result.heldCases());
        assertEquals(Set.of("Held: 30 cases on LINE_B, run R3"), result.warnings());
        assertEquals(150L, result.grandShippableTotal());
    }

    @Test
    void mergesTwoTallyResultsImmutably() {
        TallyResult first = TallyResult.fromRecords(List.of(
                new ProductionRecord.StandardRun("LINE_A", "R1", 80L),
                new ProductionRecord.QualityHoldRun("LINE_A", "R2", 20L)));
        TallyResult second = TallyResult.fromRecords(List.of(
                new ProductionRecord.StandardRun("LINE_A", "R3", 40L),
                new ProductionRecord.StandardRun("LINE_C", "R4", 60L)));

        TallyResult merged = first.merge(second);

        assertEquals(Map.of("LINE_A", 120L, "LINE_C", 60L), merged.totalsByLine());
        assertEquals(20L, merged.heldCases());
        assertEquals(180L, merged.grandShippableTotal());
    }

    @Test
    void closesReaderEvenWhenParsingFails() {
        AtomicBoolean closed = new AtomicBoolean(false);
        LogFileReader reader = new LogFileReader(
                path -> new BufferedReader(new StringReader("LINE_A,R1,UNKNOWN_TYPE,10\n")) {
                    @Override
                    public void close() throws IOException {
                        closed.set(true);
                        super.close();
                    }
                },
                LogFileReader::parseCsvLine);

        LogProcessingException ex = assertThrows(
                LogProcessingException.class,
                () -> reader.readFile(Path.of("bad_shift.log")));

        assertTrue(closed.get());
        assertTrue(ex.getMessage().contains("bad_shift.log"));
        assertTrue(ex.getMessage().contains("line 1"));
    }

    @Test
    void wrapsIoExceptionWithFileContext() {
        LogFileReader reader = new LogFileReader(
                path -> {
                    throw new IOException("disk offline");
                },
                LogFileReader::parseCsvLine);

        LogProcessingException ex = assertThrows(
                LogProcessingException.class,
                () -> reader.readFile(Path.of("missing.log")));

        assertTrue(ex.getMessage().contains("missing.log"));
    }

    @Test
    void rejectsNonPositiveThreadCount(@TempDir Path tempDir) {
        BatchCoordinator coordinator = new BatchCoordinator(
                new LogFileReader(
                        p -> Files.newBufferedReader(p, StandardCharsets.UTF_8),
                        LogFileReader::parseCsvLine));

        assertThrows(IllegalArgumentException.class, () -> coordinator.tally(tempDir, 0));
    }

    @Test
    void returnsEmptyTallyWhenDirectoryHasNoLogs(@TempDir Path tempDir) throws IOException {
        Files.writeString(tempDir.resolve("EXPECTED.txt"), "0,0,0\n");
        BatchCoordinator coordinator = new BatchCoordinator(
                new LogFileReader(
                        p -> Files.newBufferedReader(p, StandardCharsets.UTF_8),
                        LogFileReader::parseCsvLine));

        TallyResult result = coordinator.tally(tempDir, 2);

        assertEquals(TallyResult.empty(), result);
    }

    @Test
    void talliesMultipleLogFilesConcurrentlyAndClosesAllReaders(@TempDir Path tempDir)
            throws IOException {
        Files.writeString(tempDir.resolve("LINE_A_shift01.log"),
                "LINE_A,A-1,STANDARD,100\nLINE_A,A-2,QUALITY_HOLD,15\n");
        Files.writeString(tempDir.resolve("LINE_B_shift01.log"),
                "LINE_B,B-1,STANDARD,200\n");
        Files.writeString(tempDir.resolve("NOTES.txt"), "ignored non-log file\n");

        AtomicInteger opened = new AtomicInteger();
        AtomicInteger closed = new AtomicInteger();
        BatchCoordinator coordinator = new BatchCoordinator(
                new LogFileReader(
                        path -> {
                            opened.incrementAndGet();
                            BufferedReader delegate =
                                    Files.newBufferedReader(path, StandardCharsets.UTF_8);
                            return new BufferedReader(delegate) {
                                @Override
                                public void close() throws IOException {
                                    closed.incrementAndGet();
                                    super.close();
                                }
                            };
                        },
                        LogFileReader::parseCsvLine));

        TallyResult result = coordinator.tally(tempDir, 4);

        assertEquals(Map.of("LINE_A", 100L, "LINE_B", 200L), result.totalsByLine());
        assertEquals(15L, result.heldCases());
        assertEquals(Set.of("Held: 15 cases on LINE_A, run A-2"), result.warnings());
        assertEquals(300L, result.grandShippableTotal());
        assertEquals(2, opened.get());
        assertEquals(2, closed.get());
    }

    @Test
    void propagatesWorkerFailureInsteadOfSwallowing(@TempDir Path tempDir) throws IOException {
        Files.writeString(tempDir.resolve("LINE_A_shift01.log"), "BAD_ROW\n");
        BatchCoordinator coordinator = new BatchCoordinator(
                new LogFileReader(
                        p -> Files.newBufferedReader(p, StandardCharsets.UTF_8),
                        LogFileReader::parseCsvLine));

        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> coordinator.tally(tempDir, 2));

        assertTrue(ex.getCause() instanceof LogProcessingException);
    }
}
