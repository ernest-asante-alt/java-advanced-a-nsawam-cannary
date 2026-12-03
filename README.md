# Nsawam Cannery: Nightly Production Tally

Nightly batch job that reads the day's shift logs from `data/` (one file per production line per shift), totals shippable cases per production line, and tracks quality-hold cases and held-run notes separately.

## Architecture

- **`ProductionRecord`** — Sealed record hierarchy (`StandardRun`, `QualityHoldRun`) ensuring compile-time exhaustiveness when new run types (such as rework runs) are introduced.
- **`TallyResult`** — Immutable tally snapshot and deterministic merger.
- **`LogFileReader`** — Resource-safe shift log reader and validator (`try-with-resources`, UTF-8, contextual file/line error reporting).
- **`BatchCoordinator`** — Concurrent batch orchestrator using `ExecutorService` and isolated per-file tasks.
- **`BatchTally`** — CLI entry point (`run`, `stress`, `generate`) and report printer.

## Running

Requires Java 21+ (Maven or `javac`). Sample shift logs and expected totals are in `data/`.

```bash
# compile and run unit tests
mvn test

# or compile directly with javac
javac -d target/classes -sourcepath src/main/java src/main/java/BatchTally.java

# run the nightly tally and print line totals
java -cp target/classes BatchTally run

# run the stress harness (default 200 runs on 16 threads)
java -cp target/classes BatchTally stress
java -cp target/classes BatchTally stress 500 8     # runs, then threads

# regenerate sample data and data/EXPECTED.txt
java -cp target/classes BatchTally generate
```

See [DIAGNOSIS.md](DIAGNOSIS.md) for the root-cause diagnosis, before/after stress evidence, design rationale, and validation improvements.
