package com.amalitech.cannery;

import com.amalitech.cannery.LogFileReader.LogProcessingException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Orchestrates concurrent shift-log processing and merges isolated worker tallies.
 */
public final class BatchCoordinator {

    private static final long BATCH_TIMEOUT_MINUTES = 1L;
    private static final String LOG_EXTENSION = ".log";

    private final LogFileReader logFileReader;

    public BatchCoordinator(LogFileReader logFileReader) {
        this.logFileReader = Objects.requireNonNull(
                logFileReader, "logFileReader must not be null");
    }

    public TallyResult tally(Path dataDirectory, int threads) {
        Objects.requireNonNull(dataDirectory, "dataDirectory must not be null");
        if (threads <= 0) {
            throw new IllegalArgumentException("Thread count must be positive: " + threads);
        }

        List<Callable<TallyResult>> tasks = toTasks(listLogFiles(dataDirectory));
        if (tasks.isEmpty()) {
            return TallyResult.empty();
        }
        return executeAll(tasks, threads);
    }

    private TallyResult executeAll(List<Callable<TallyResult>> tasks, int threads) {
        TallyResult combined = TallyResult.empty();
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<TallyResult>> futures =
                    pool.invokeAll(tasks, BATCH_TIMEOUT_MINUTES, TimeUnit.MINUTES);
            for (Future<TallyResult> future : futures) {
                combined = combined.merge(awaitResult(future));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Batch tally was interrupted", e);
        }
        return combined;
    }

    private List<Callable<TallyResult>> toTasks(List<Path> files) {
        return files.stream()
                .map(file -> (Callable<TallyResult>) () -> logFileReader.readFile(file))
                .toList();
    }

    private static List<Path> listLogFiles(Path dataDirectory) {
        try (Stream<Path> paths = Files.list(dataDirectory)) {
            return paths
                    .filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(LOG_EXTENSION))
                    .sorted(Comparator.naturalOrder())
                    .toList();
        } catch (IOException e) {
            throw new LogProcessingException(
                    "Could not list shift logs in " + dataDirectory, e);
        }
    }

    private static TallyResult awaitResult(Future<TallyResult> future)
            throws InterruptedException {
        if (future.isCancelled()) {
            throw new IllegalStateException(
                    "Batch tally timed out after " + BATCH_TIMEOUT_MINUTES + " minute(s)");
        }
        try {
            return future.get();
        } catch (ExecutionException e) {
            throw new IllegalStateException(
                    "Worker failed while processing shift logs", e.getCause());
        }
    }
}
