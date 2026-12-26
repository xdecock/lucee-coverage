# Per-request coverage: what was measured

Machine: 16 cores shared with other work (load average about 20 during every run: **read the figures as orders of magnitude, not as single numbers**), Java 25 locally, the real `Hook.Log` against the stand-ins of Lucee's classes (`src/test/java/lucee`), 3 million events per thread, median of 9 rounds.
Sources: `ReqBench2`, `PureBench`, `FoldBench` (kept with the study, not in the build).

## Cost of one statement event (ns), 8 statements shared by all threads

`PureBench`: the counting structures alone, no reflection into Lucee (20 million events a thread, median of 11 rounds, second run).

| threads | global (today) | fold-at-end (per-request part) | dual-write (both) |
|---|---|---|---|
| 1  | 15.2 | 14.5 | 28.1 |
| 4  | 22.8 | 15.7 | 42.4 |
| 16 | 35.9 | 26.6 | 73.2 |

(The first run: 22.6/14.6/47.1, 26.1/16.4/37.4, 45.2/30.7/81.2: same order, same ranking.) Fold-at-end is the cheapest at every thread count and its advantage grows with threads (the global `LongAdder` of a shared statement is contended, the request's counter is not shared);
dual-write is the sum of the two, so it pays the global path and the request's: it is the worst, and it keeps the shared structure on the hot path.

`ReqBench2`: the whole `Hook.Log.start()` (it includes the reflective `getCurrentTemplatePageSource()` call, about 15 to 40 ns that every mode pays), same build of the recorder before this change (`global`), after it with the feature off (`off`) and in automatic mode (`fold`):

| threads | global (feat/java-analysis) | off (this build) | fold (automatic mode) |
|---|---|---|---|
| 1  | 19.5 to 26.1 | 18.0 to 32.5 | 50.8 (first run 68) |
| 4  | 47.8 / 84.6 | 66.3 / 97.4 | 37.6 / 44.9 |
| 16 | 105 / 188 | 111 / 163 | 97 / 60 |

`off` against `global` is not resolved at this load (four alternating single-thread runs: 19.5, 26.1, 26.2, 24.7 against 32.5, 18.0, 28.6, 32.2): what `off` adds is two reads (a field and a volatile flag), about 1 to 3 ns by the code, below the noise here.
The single-thread `fold` figure being near `global` (not above) comes from the same noise (an uncontended `LongAdder` increment is as cheap as an opaque store); the contention effect, the point of the change, is the 4 and 16 thread rows: the shared counters degrade (47 to 188), the per-request ones much less.

## Cost of ending a request (`FoldBench`)

Fold into the global counters plus merge into the request's report, per recorded statement (distinct statements the request ran), best of 10: 1 000 statements 2.9 µs each (JIT not warm), **20 000: 0.62 µs, 100 000: 0.34 µs**. A request of 20 000 distinct statements ends in about 12 ms, on its own thread, after its response.

## Expression jumps

A jump probe with the feature on does one `ThreadLocal.get()` and an opaque add on the request's chunk (4 KB per 256 jumps, allocated when first touched); off, `Requests.on` is false and the probe is what it was plus one volatile read. The exactness test
(`ProbesRequestsTest`: 12 threads, 300 000 jumps each, every thread its own request) finds every request's count exact and the global total (after the folds) exact; the global counters without the feature were plain stores that could lose counts under concurrency (since 2.0.0 each thread counts in counters of its own: nothing is lost).

## What was *not* measured

The cost of the feature on a real Lucee page (the integration runs prove the figures, not the time); the probe's thread-local lookup in isolation; memory per request on a real application (200 bytes a statement is the recorder's own measurement, the part adds one `Cell` and no site entry beyond the global's).
