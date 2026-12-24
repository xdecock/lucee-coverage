# The branch analysis in Java (Lucee 7)

**Design (decided before the port).**
1. *Where.* `io.github.xdecock.luceecoverage.BranchAnalysis` (facade, in the exported package) and the package `...analysis` (`Ast`, `Decisions`, `Branches`,
   `Expressions`, `Spans`, `StringExpressions`, `LoggedStatements`) are part of `src/main`: they ship in **both** jars (the bundle and the agent, like `Coverage`), so CFML reaches them with the same `createObject("java", ...)`.
2. *Reaching Lucee.* No compile-time dependency and no new type linked: the only Lucee class used is `lucee.runtime.util.AstUtil` (public static `astFromPath(Object)`, Lucee 7.0.0.296+), found
   by reflection in the class loader of a Lucee class the caller hands in (`getPageContext().getClass()`, or the page class), then the context class loader. The agent cannot link Lucee types (it is on the boot classpath), so reflection is the
   one way for both jars; `Probes`/`Hook` already work like that. The jumps come from `Probes.jumps` (via `Coverage.jumps`), the offsets from `PageHits`, as before.
3. *The AST.* `astFromPath` gives a `StructImpl` of nested `StructImpl` / `ArrayImpl` / strings / booleans / numbers. `Ast.convert` copies it once into `LinkedHashMap`s and `ArrayList`s (keys in the order the struct iterates them,
   a key holding null left out) so that the walkers are plain Java, testable with a tree built by hand (`Nodes` in the tests), and nothing of the parse is kept after the file is analysed (`Prepared` keeps decisions and expected jumps: a few small objects).
4. *The walk.* A line-by-line port of the CFML (`Decisions.cfc`, `Branches.cfc`, `Expressions.cfc`, `Spans.cfc`, `StringExpressions.cfc` and `hasLoggedStatements` of `Coverage.cfc`), which **stay the reference**: same walk (over an expression the CFML keeps a list instead of recursing, and so do the Java walks that see the whole tree, `Decisions` and `LoggedStatements`; `Expressions` recurses on a tree cut at the limit: see usage.md, long condition chains),
   same order of children (the same sort with the same comparator), same quirks.
5. *Consumption.* `Coverage.cfc` gets `init(..., analysis = "auto|java|cfml")`. With `auto` (default) it uses `BranchAnalysis` when `BranchAnalysis.available(...)` says the engine can parse from Java, and the CFML components otherwise (Lucee before 7.0.0.296: no branches at all, as before).
   `analyzeBranches()` calls `BranchAnalysis.analyse(...)` per file, which returns maps and lists in the shapes of the CFML answers (`branches`, `branchCovered`, `branchTotal`, the `expression*` entries, the lines to add); `nativeValue()` turns them into CFML structs and arrays,
   so `report()`, `capabilities()`, `lines()`, `branches()`, `getBranchesNotMeasured()` and the files written are the same. `begin()`'s preparation thread (level `full`) keeps its role: it calls `BranchAnalysis.prepare(...)`.
   Java is called from the request thread and from that thread; the analysis creates no thread of its own.

## What is ported, what is left to the CFML

Everything the CFML analysis does is ported: the decisions of the statements (if / else if / else chains, switch, the loops with the do-while rule `reached = -1`, catch, the tag forms), the counts (`Branches.cfc`), the expressions and their match with the jumps
(`Expressions.cfc`: the model V/T, tries, loops, dead code, null literals, `unmeasured`), the spans (`Spans.cfc`: UTF-16, trimmed, the completion algorithm), the string expressions (`string-expression`), the sort of the decisions, the lines added for an else if,
the `analysis-failed` fallback of the expressions and the `not-instrumented` rule (`LoggedStatements`). Left in CFML: the orchestration of `Coverage.cfc` (`analysisOf`, `analyseFile`, the CRC check, `measureFile`), and the whole analysis on an engine that cannot parse from Java (the fallback).

## Quirks of the reference that are ported, not fixed

- `for (;;)` (a `for` with no condition) has no `test` key: the CFML `Expressions.walk` reads `node.test` and fails (`key [TEST] doesn't exist`), so **the expressions of the whole file are reported as not measured** (`analysis-failed` for every line that has a jump), with and without full null support. The Java analysis throws the same way and gives the same answer. The statement decisions of the file are kept.
- Ties in the order of two statements that start on the same line but end on different ones (the keys of an unordered struct in CFML, insertion order in Java) are broken by the later sort on the span position; no case where they differ was found.
- The message of `expressionError` and of an `unanalysed` reason is the one of the Java exception, not of the CFML one (the cases they cover are `for (;;)` above, a source that cannot be read or parsed). Nothing reads them but `summary.txt`.

## Equivalence

`test/branches/equivalence/run.sh [image] [testbox-dir]` (Docker, the agent with `expressions`): `compare.cfm` records the fixtures, measures every file twice, analyses them with `analysis = "cfml"` and with `analysis = "java"`, and compares the files after `analyzeBranches()`
(branches, spans, counts, the lines added, `expressionUnmeasured`, `expressionLinesNotMeasured`, `expressionError`) and the API of each file (`lines`, `branches`, `getBranchesNotMeasured`), as canonical text. Corpora: `test/branches/src` (8 files), `test/branches/expressions/src` (24),
`test/branches/equivalence/edge` (4: shapes the fixtures lack, a `for (;;)`, BOM, tags and script mixed) and, when a directory is given, a checkout with a `system` folder (TestBox 2.4.8: 163 files). Result on Lucee 7.1: **199 files** (+ the 8 fixtures again with full null support), 3,617 decisions of statements and expressions, **0 differences**.
The expected listings of `run.sh` and `expressions.sh` pass unchanged with the Java path on (they run `analysis = "auto"`).

## Cost

TestBox 2.4.8 `system/` (163 files, none run: the pages are loaded, the analysis counts zero hits), Lucee 7.1, whole `analyzeBranches()` (parse, decisions, expressions, spans, counting):

| | CFML | Java |
|---|---|---|
| first pass in the JVM | 7.0 to 12 s | 1.0 to 1.2 s |
| second pass | 6.7 to 8.9 s | 0.6 to 0.8 s |

(of the Java time, about 1.6 ms a file is `astFromPath` itself, 0.7 ms the copy of the AST, 1 ms `Expressions.find`, 0.3 ms `Decisions`, 0.2 ms the counting, and about 2 ms the conversion of the answer into CFML structs.)
Memory: the copy of one file's AST is garbage as soon as the file is done (no cache of ASTs, no retained text); `Prepared` keeps the decisions and the expected jumps (kilobytes a file). Class loading: about ten small classes, loaded once, in the bundle's or the boot class loader; `AstUtil` is found by reflection, not linked. No new thread.

## Risks

- **Reflection on `AstUtil.astFromPath`**: a public static method of Lucee 7, not a documented API. If a Lucee 7.x renames it, `available()` is false and `auto` falls back to the CFML (which calls the `astFromPath` function): the answers stay the same, slower.
- **The AST format is not stable** (it changed between 7.0 and 7.1: the alternate of a nested ternary). The CFML and the Java walk the same format with the same assumptions, so a change breaks both alike; the equivalence run (`run.sh`) is the guard, and the CFML stays the reference.
- Verified on Lucee 7.1 (`lucee/lucee:7.1`) and 8.0.0.310 (`lucee/lucee:8.0`, same results), in bundle mode (`run.sh`) and with the agent (`expressions.sh`, the equivalence run). Lucee 7.0.0.296+ was not run.
