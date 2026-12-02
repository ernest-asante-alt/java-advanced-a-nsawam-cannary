import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

// Nsawam Cannery: nightly production tally.
// Reads the day's shift logs, one file per production line per shift, and totals
// how many cases each line produced. Quality-hold cases are counted apart, because
// held stock cannot be shipped yet. It works most nights. Run "stress" to see the
// trouble the team keeps hitting.
public class BatchTally {

    static final int FILES = 150;
    static final int RECORDS_PER_FILE = 60;
    static final Path DATA = Paths.get("data");

    // Shared tallies. These are final, so they are safe to share... right?
    final Map<String, Long> totals = new HashMap<>();   // shippable cases per production line
    long heldCases = 0;                                   // quality-hold cases, counted apart
    final List<String> warnings = new ArrayList<>();     // one note per held run, for the morning shift

    // Counts every log reader opened and closed. The stress mode reports them.
    static final AtomicInteger READERS_OPENED = new AtomicInteger();
    static final AtomicInteger READERS_CLOSED = new AtomicInteger();

    public static void main(String[] args) throws Exception {
        String cmd = args.length > 0 ? args[0] : "run";
        switch (cmd) {
            case "generate" -> generate();
            case "stress" -> stress(args.length > 1 ? Integer.parseInt(args[1]) : 200,
                                    args.length > 2 ? Integer.parseInt(args[2]) : 16);
            default -> new BatchTally().runOnce();
        }
    }

    // Read one log file and add its records to the shared tallies.
    void processFile(Path f) {
        try {
            BufferedReader r = openLog(f);
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split(",");
                String key = p[0];
                String id = p[1];
                String type = p[2];
                long value = Long.parseLong(p[3]);
                if (type.equals("STANDARD")) {
                    totals.put(key, totals.getOrDefault(key, 0L) + value);
                } else if (type.equals("QUALITY_HOLD")) {
                    heldCases = heldCases + value;
                    addWarning("Held: " + value + " cases on " + key + ", run " + id);
                }
            }
        } catch (IOException e) {
            System.out.println("could not read " + f + ": " + e.getMessage());
        }
    }

    void addWarning(String msg) {
        boolean seen = false;
        for (String w : warnings) {
            if (w.equals(msg)) { seen = true; break; }
        }
        if (!seen) warnings.add(msg);
    }

    long tally(int threads) throws Exception {
        totals.clear(); heldCases = 0; warnings.clear();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        for (Path f : listData()) pool.execute(() -> processFile(f));
        pool.shutdown();
        pool.awaitTermination(1, TimeUnit.MINUTES);
        long grand = 0;
        for (long v : totals.values()) grand += v;
        return grand;
    }

    void runOnce() throws Exception {
        long grand = tally(8);
        System.out.println("Shippable cases per line:");
        new TreeMap<>(totals).forEach((k, v) -> System.out.println("  " + k + ": " + v));
        System.out.println("Held cases: " + heldCases + " (" + warnings.size() + " held runs)");
        System.out.println("Grand shippable total: " + grand);
    }

    static BufferedReader openLog(Path f) throws IOException {
        READERS_OPENED.incrementAndGet();
        return new BufferedReader(new FileReader(f.toFile())) {
            @Override public void close() throws IOException {
                READERS_CLOSED.incrementAndGet();
                super.close();
            }
        };
    }

    static List<Path> listData() throws IOException {
        List<Path> out = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(DATA, "*.log")) {
            for (Path p : ds) out.add(p);
        }
        out.sort(Comparator.naturalOrder());
        return out;
    }

    // ---------------------------------------------------------------- generate
    static void generate() throws IOException {
        Files.createDirectories(DATA);
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(DATA, "*.log")) {
            for (Path p : ds) Files.delete(p);
        }
        Random rnd = new Random(42);
        long expectedGrand = 0, expectedScalar = 0;
        Set<String> expectedWarnings = new HashSet<>();
        for (int i = 0; i < FILES; i++) {
            StringBuilder sb = new StringBuilder();
            String lineId = "LINE_" + (char) ('A' + (i % 3));
            int shift = i / 3 + 1;
            for (int j = 0; j < RECORDS_PER_FILE; j++) {
                String runId = lineId + "-S" + shift + "-" + (j + 1);
                long cases = 40 + rnd.nextInt(121);
                if (rnd.nextInt(12) == 0) {
                    sb.append(lineId).append(',').append(runId).append(",QUALITY_HOLD,").append(cases).append('\n');
                    expectedScalar += cases;
                    expectedWarnings.add("Held: " + cases + " cases on " + lineId + ", run " + runId);
                } else {
                    sb.append(lineId).append(',').append(runId).append(",STANDARD,").append(cases).append('\n');
                    expectedGrand += cases;
                }
            }
            Files.writeString(DATA.resolve(String.format("%s_shift%02d.log", lineId, shift)), sb.toString());
        }
        Files.writeString(DATA.resolve("EXPECTED.txt"),
                expectedGrand + "," + expectedScalar + "," + expectedWarnings.size() + "\n");
        System.out.println("Generated " + FILES + " files. Expected: grand total " + expectedGrand
                + ", held cases " + expectedScalar + ", " + expectedWarnings.size() + " held-run notes.");
    }

    // ---------------------------------------------------------------- stress
    static void stress(int runs, int threads) throws Exception {
        String[] e = Files.readString(DATA.resolve("EXPECTED.txt")).trim().split(",");
        long expGrand = Long.parseLong(e[0]), expScalar = Long.parseLong(e[1]);
        int expWarnings = Integer.parseInt(e[2]);
        AtomicInteger crashedWorkers = new AtomicInteger();
        Thread.setDefaultUncaughtExceptionHandler((t, ex) -> crashedWorkers.incrementAndGet());
        READERS_OPENED.set(0);
        READERS_CLOSED.set(0);
        int wrong = 0, crashedRuns = 0, shown = 0;
        for (int i = 0; i < runs; i++) {
            int before = crashedWorkers.get();
            BatchTally job = new BatchTally();
            long grand = job.tally(threads);
            boolean crashed = crashedWorkers.get() > before;
            boolean bad = grand != expGrand || job.heldCases != expScalar || job.warnings.size() != expWarnings;
            if (crashed) crashedRuns++;
            if (bad) wrong++;
            if ((crashed || bad) && shown++ < 10) {
                System.out.println("run " + i + ": grand " + grand + " (expected " + expGrand + "), held cases "
                        + job.heldCases + " (expected " + expScalar + "), held-run notes " + job.warnings.size()
                        + " (expected " + expWarnings + ")" + (crashed ? ", a worker thread crashed" : ""));
            }
        }
        System.out.println("--- " + runs + " runs on " + threads + " threads: " + wrong + " wrong, "
                + crashedRuns + " with a crashed worker, " + (runs - wrong) + " correct");
        System.out.println("--- log readers opened: " + READERS_OPENED.get() + ", closed: " + READERS_CLOSED.get());
    }
}
