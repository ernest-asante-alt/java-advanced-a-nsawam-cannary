import com.amalitech.cannery.BatchCoordinator;
import com.amalitech.cannery.LogFileReader;
import com.amalitech.cannery.TallyResult;
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * CLI entry point, stress harness, and sample data generator for Nsawam Cannery.
 */
public class BatchTally {

    static final int FILES = 150;
    static final int RECORDS_PER_FILE = 60;
    static final Path DATA = Paths.get("data");

    private static final int DEFAULT_RUN_THREADS = 8;
    private static final int DEFAULT_STRESS_RUNS = 200;
    private static final int DEFAULT_STRESS_THREADS = 16;
    private static final int MAX_SHOWN_FAILURES = 10;
    private static final long RANDOM_SEED = 42L;
    private static final int LINE_COUNT = 3;
    private static final int MIN_CASES = 40;
    private static final int CASE_RANGE = 121;
    private static final int QUALITY_HOLD_MODULUS = 12;

    static final AtomicInteger READERS_OPENED = new AtomicInteger();
    static final AtomicInteger READERS_CLOSED = new AtomicInteger();

    private final BatchCoordinator coordinator;

    public BatchTally() {
        this(new BatchCoordinator(
                new LogFileReader(BatchTally::openLog, LogFileReader::parseCsvLine)));
    }

    public BatchTally(BatchCoordinator coordinator) {
        this.coordinator = coordinator;
    }

    public static void main(String[] args) throws IOException {
        String cmd = args.length > 0 ? args[0] : "run";
        switch (cmd) {
            case "generate" -> generate();
            case "stress" -> stress(
                    args.length > 1 ? Integer.parseInt(args[1]) : DEFAULT_STRESS_RUNS,
                    args.length > 2 ? Integer.parseInt(args[2]) : DEFAULT_STRESS_THREADS);
            default -> new BatchTally().runOnce();
        }
    }

    TallyResult tally(int threads) {
        return coordinator.tally(DATA, threads);
    }

    void runOnce() {
        TallyResult result = tally(DEFAULT_RUN_THREADS);
        printReport(result);
    }

    private static void printReport(TallyResult result) {
        System.out.println("Shippable cases per line:");
        result.totalsByLine().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> System.out.println(
                        "  " + entry.getKey() + ": " + entry.getValue()));
        System.out.println("Held cases: " + result.heldCases()
                + " (" + result.warnings().size() + " held runs)");
        System.out.println("Grand shippable total: " + result.grandShippableTotal());
    }

    static BufferedReader openLog(Path file) throws IOException {
        READERS_OPENED.incrementAndGet();
        BufferedReader delegate = Files.newBufferedReader(file, StandardCharsets.UTF_8);
        return new BufferedReader(delegate) {
            @Override
            public void close() throws IOException {
                READERS_CLOSED.incrementAndGet();
                super.close();
            }
        };
    }

    static void generate() throws IOException {
        Files.createDirectories(DATA);
        deleteExistingLogs();

        Random rnd = new Random(RANDOM_SEED);
        long expectedGrand = 0L;
        long expectedHeld = 0L;
        Set<String> expectedWarnings = new HashSet<>();

        for (int i = 0; i < FILES; i++) {
            String lineId = "LINE_" + (char) ('A' + (i % LINE_COUNT));
            int shift = i / LINE_COUNT + 1;
            ShiftContent content = buildShiftContent(lineId, shift, rnd, expectedWarnings);
            expectedGrand += content.standardCases();
            expectedHeld += content.heldCases();
            Files.writeString(
                    DATA.resolve(String.format("%s_shift%02d.log", lineId, shift)),
                    content.body());
        }
        writeExpectedFile(expectedGrand, expectedHeld, expectedWarnings.size());
    }

    private static void deleteExistingLogs() throws IOException {
        try (Stream<Path> paths = Files.list(DATA)) {
            for (Path path : paths.filter(p -> p.toString().endsWith(".log")).toList()) {
                Files.delete(path);
            }
        }
    }

    private static ShiftContent buildShiftContent(
            String lineId, int shift, Random rnd, Set<String> warnings) {
        StringBuilder sb = new StringBuilder();
        long standardCases = 0L;
        long heldCases = 0L;
        for (int j = 0; j < RECORDS_PER_FILE; j++) {
            String runId = lineId + "-S" + shift + "-" + (j + 1);
            long cases = MIN_CASES + rnd.nextInt(CASE_RANGE);
            if (rnd.nextInt(QUALITY_HOLD_MODULUS) == 0) {
                sb.append(lineId).append(',').append(runId)
                        .append(",QUALITY_HOLD,").append(cases).append('\n');
                heldCases += cases;
                warnings.add("Held: " + cases + " cases on " + lineId + ", run " + runId);
            } else {
                sb.append(lineId).append(',').append(runId)
                        .append(",STANDARD,").append(cases).append('\n');
                standardCases += cases;
            }
        }
        return new ShiftContent(sb.toString(), standardCases, heldCases);
    }

    private static void writeExpectedFile(
            long expectedGrand, long expectedHeld, int warningCount) throws IOException {
        Files.writeString(
                DATA.resolve("EXPECTED.txt"),
                expectedGrand + "," + expectedHeld + "," + warningCount + "\n");
        System.out.println("Generated " + FILES + " files. Expected: grand total " + expectedGrand
                + ", held cases " + expectedHeld + ", " + warningCount + " held-run notes.");
    }

    static void stress(int runs, int threads) throws IOException {
        ExpectedCounts expected = readExpectedCounts();
        AtomicInteger crashedWorkers = new AtomicInteger();
        Thread.setDefaultUncaughtExceptionHandler((t, ex) -> crashedWorkers.incrementAndGet());
        READERS_OPENED.set(0);
        READERS_CLOSED.set(0);

        int wrong = 0;
        int crashedRuns = 0;
        int shown = 0;
        for (int i = 0; i < runs; i++) {
            int before = crashedWorkers.get();
            TallyResult tally = new BatchTally().tally(threads);
            boolean crashed = crashedWorkers.get() > before;
            boolean bad = isMismatch(tally, expected);
            if (crashed) {
                crashedRuns++;
            }
            if (bad) {
                wrong++;
            }
            if ((crashed || bad) && shown++ < MAX_SHOWN_FAILURES) {
                printMismatch(i, tally, expected, crashed);
            }
        }
        printStressSummary(runs, threads, wrong, crashedRuns);
    }

    private static ExpectedCounts readExpectedCounts() throws IOException {
        String[] parts = Files.readString(DATA.resolve("EXPECTED.txt")).trim().split(",");
        return new ExpectedCounts(
                Long.parseLong(parts[0]),
                Long.parseLong(parts[1]),
                Integer.parseInt(parts[2]));
    }

    private static boolean isMismatch(TallyResult tally, ExpectedCounts expected) {
        return tally.grandShippableTotal() != expected.grand()
                || tally.heldCases() != expected.held()
                || tally.warnings().size() != expected.warnings();
    }

    private static void printMismatch(
            int runIndex, TallyResult tally, ExpectedCounts expected, boolean crashed) {
        System.out.println("run " + runIndex + ": grand " + tally.grandShippableTotal()
                + " (expected " + expected.grand() + "), held cases " + tally.heldCases()
                + " (expected " + expected.held() + "), held-run notes "
                + tally.warnings().size() + " (expected " + expected.warnings() + ")"
                + (crashed ? ", a worker thread crashed" : ""));
    }

    private static void printStressSummary(
            int runs, int threads, int wrong, int crashedRuns) {
        System.out.println("--- " + runs + " runs on " + threads + " threads: " + wrong
                + " wrong, " + crashedRuns + " with a crashed worker, "
                + (runs - wrong) + " correct");
        System.out.println("--- log readers opened: " + READERS_OPENED.get()
                + ", closed: " + READERS_CLOSED.get());
    }

    private record ShiftContent(String body, long standardCases, long heldCases) {
    }

    private record ExpectedCounts(long grand, long held, int warnings) {
    }
}
