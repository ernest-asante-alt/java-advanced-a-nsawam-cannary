# Diagnosis: Nsawam Cannery Nightly Production Tally

---

## 1. Baseline Observations ("Before" Evidence)

Expected values from `data/EXPECTED.txt` (150 shift logs, 60 records each):
- **Grand shippable total:** `822257` | **Held cases:** `73815` | **Held-run notes:** `740`

Observed outputs on the unmodified starter code:
- **`BatchTally run` (8 threads):** Crashed worker threads with `ConcurrentModificationException` in `addWarning()`. Printed `Grand shippable total: 585407` and `Held cases: 56714 (503 held runs)`.
- **`BatchTally stress` (200 runs, 16 threads — Run 1):** `200 wrong, 34 with a crashed worker, 0 correct` | `log readers opened: 30000, closed: 0`
- **`BatchTally stress 200 16` (Run 2):** `200 wrong, 35 with a crashed worker, 0 correct` | `log readers opened: 30000, closed: 0`
- **`BatchTally stress 500 8`:** `500 wrong, 84 with a crashed worker, 0 correct` | `log readers opened: 75000, closed: 0`

**Summary:** File descriptor leaks are **deterministic** (`0` closed on every run). Wrong totals and worker crashes are **intermittent and load-dependent**, changing on every run with thread scheduling.

---

## 2. Top 5 Defects (Ranked by Business Risk)

### 1. Non-Thread-Safe `HashMap` & Non-Atomic Updates on `totals` *(Rank #1 — Highest Risk)*
- **a. Defect & Location:** `totals` is a plain `HashMap<String, Long>` (`BatchTally.java:19`) updated concurrently via `totals.put(key, totals.getOrDefault(key, 0L) + value)` (`BatchTally.java:49`).
- **b. Root Cause:** `final` only locks the reference, not the map's contents. `getOrDefault` + `put` is a non-atomic read-modify-write race: concurrent threads read the same old value and overwrite each other's updates, and concurrent writes can corrupt `HashMap` buckets.
- **c. Failure Pattern:** **Intermittent under load.** Every stress run (`200/200`, `500/500`) produced different wrong `grand` totals.
- **d. Business Risk:** **Most dangerous.** The job finishes cleanly with no error and prints plausible but false shippable totals, leading to wrong dispatch decisions and manual recounts.

### 2. Unclosed `BufferedReader` File Descriptor Leak *(Rank #2)*
- **a. Defect & Location:** `openLog(Path f)` (`BatchTally.java:87-95`) is opened in `processFile(Path f)` (`BatchTally.java:40`) without `try-with-resources` or `close()`.
- **b. Root Cause:** Each `FileReader` holds an OS file handle until `close()` is called. Because it is never closed, every file read leaks a file descriptor.
- **c. Failure Pattern:** **Deterministic.** `READERS_CLOSED` is `0` on every run (`30,000` leaked in 200 runs; `75,000` leaked in 500 runs). The crash ("Too many open files") appears once cumulative runs hit the OS limit.
- **d. Business Risk:** Exhausts server file handles during long or repeated runs, halting the night job and other processes on the host.

### 3. Non-Thread-Safe `ArrayList` (`warnings`) & `addWarning()` Race *(Rank #3)*
- **a. Defect & Location:** `warnings` is a plain `ArrayList<String>` (`BatchTally.java:21`) iterated and modified concurrently in `addWarning(String msg)` (`BatchTally.java:60-66`).
- **b. Root Cause:** `ArrayList`'s fail-fast iterator checks `modCount`. When one thread calls `warnings.add()` while another iterates `for (String w : warnings)`, it throws `ConcurrentModificationException`. Concurrent `add()`s also risk `ArrayIndexOutOfBoundsException` or duplicate notes.
- **c. Failure Pattern:** **Intermittent under load.** Crashed workers in `34/200`, `35/200`, and `84/500` stress runs (and in `run`), dropping notes to `75`–`713` (expected `740`).
- **d. Business Risk:** A crashed worker abandons all remaining records in its shift log, causing large undercounts and missing quality-hold alerts.

### 4. Unsynchronized Read-Modify-Write on `long heldCases` *(Rank #4)*
- **a. Defect & Location:** `long heldCases = 0` (`BatchTally.java:20`) updated via `heldCases = heldCases + value` (`BatchTally.java:51`).
- **b. Root Cause:** Incrementing a shared `long` is a non-atomic read-add-write sequence with no synchronization or memory-visibility guarantee.
- **c. Failure Pattern:** **Intermittent under load.** Because `QUALITY_HOLD` records are rarer (~1 in 12), some runs match `73,815` by luck while colliding threads lose updates (`73,500`–`73,642`).
- **d. Business Risk:** Quarantined stock is silently under-counted, creating discrepancies between held pallets and morning reports.

### 5. Swallowed `IOException` & Unchecked Worker / Timeout Failures *(Rank #5)*
- **a. Defect & Location:** `processFile` catches `IOException` and only prints to `System.out` (`BatchTally.java:55-57`); `tally()` uses `pool.execute(...)` and ignores the `boolean` return of `pool.awaitTermination(1, TimeUnit.MINUTES)` (`BatchTally.java:71-73`).
- **b. Root Cause:** `pool.execute` hides worker exceptions from the caller, and ignoring `IOException` or `awaitTermination` timeouts lets `tally()` return partial totals as if all files succeeded.
- **c. Failure Pattern:** **Deterministic when I/O fails or tasks time out; silent in output.**
- **d. Business Risk:** Unreadable files or timed-out tasks produce incomplete morning totals presented as complete.

---


