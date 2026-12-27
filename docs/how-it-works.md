# How it works

## The mechanism

Lucee has a documented hook, the *execution log* (`lucee.runtime.engine.ExecutionLog`, since Lucee 4.2). When one is
configured, Lucee compiles every page with a call before each statement:

```
aload pc; <int offset>; ldc <id>; invokevirtual PageContext.exeLogStart(int, String)
```

and at runtime that call reaches the configured log's `start(offset, id)`.

- **`LineRecorder`** is that log. It counts, per template (canonical file path) and per source offset, how many times
  `start` ran. It does nothing until `Coverage.start()` is called, so the config can stay on for a server that is not
  measured, at the cost of the extra bytecode.
- **`ExecutableLines`** answers "which lines *can* run". A line no one ran never reaches the recorder, so the set comes
  from the compiled page itself: ASM reads the `exeLogStart` calls in its bytecode and collects their offsets.
- **`Coverage`** (Java) turns offsets into line numbers using the template source and returns line -> hits, with 0 for a
  line that is executable and never ran.
- **`Coverage.cfc`** walks the measured folder, loads each template (so templates no test ran are counted at 0),
  asks for the line hits and writes the reports.

Lucee only loads an execution log class from an OSGi bundle, so the jar is one (manifest in `build.gradle`; ASM is
embedded). `bin/install-bundle.sh` copies it into `lucee-server/bundles` and merges `lucee-config.json` into the
server's `.CFConfig.json`. Merged, not `-Dlucee.base.config`, which replaces the whole config and drops the extensions
and datasources.

## Which file a statement belongs to

The recorder is told an offset, not a file. The template Lucee reports as current is wrong for a closure: while a closure
defined in `A.cfc` runs on behalf of code in `B.cfc`, `getCurrentTemplatePageSource()` (and `getActiveUDF()`) name `B.cfc`, so
the closure's offsets would be read as offsets of `B.cfc`. The compiled page class that calls `exeLogStart` is always the page
of the file that contains the statement (an `include` inside a function has its own page class too). So the recorder compares
that class with the class of the current template's page: when they are the same, which is nearly always, the statement is
recorded by the template's path; when they differ, it is recorded by the page class. `Coverage.lineHits`, `offsetHits` and
`pageHitsOf` add up both for the page they are given.

Limit: a closure's statements are found through the page class, and Lucee compiles one class per page source. A file reached
through two mappings is two classes, so a closure defined in it and called from another file is only found when the page you
measure was loaded through the mapping the code ran from. Statements that are not in a closure are recorded by path and do not
have this limit.

## The recording is per JVM

The recorder is static, so it sees every request the server handles, whoever sends it. That is why one `begin()` before
Cypress and one `report()` after it measure what the browser tests reached, and why a smoke test runner and the
application it calls can be separate Lucee applications on the same server.

## Pages must be compiled with the log on

A page compiled before the log was configured has no `exeLogStart` calls and measures as empty. Start from an empty
class cache (a fresh CI server does).

## Why the log is set at startup

The log can also be switched on at runtime (`admin action="updateExecutionLog"`, no restart), and it works on Lucee
5.4 to 7.1 for pages compiled afterwards. It is not used here:

- It needs the server admin password, which a fresh CommandBox server does not have.
- Pages compiled earlier stay uninstrumented, and no cache flush we tried (`pagePoolClear()`, `systemCacheClear`,
  deleting class files, touching sources) recompiles them. A late switch gives a report that is silently short.
- The setting is persisted in `.CFConfig.json` and stays on until someone disables it.
- It relies on admin internals that differ between Lucee 5, 6 and 7.

Configuring it before the first page compiles is deterministic, and costs one restart.

## What the numbers mean

- A line is *executable* when Lucee emitted at least one statement for it. Lines Lucee does not instrument (a
  closing tag, a comment, and with the bundle a pseudo-constructor assignment: the agent logs those, see
  [the agent](agent.md#the-statements-outside-the-functions-of-a-component)) are not counted. The text between two tags is a statement for Lucee;
  whitespace-only text is left out, and a line of HTML is counted where its first visible character is (see
  [what a line report contains](usage.md#what-a-line-report-contains-tags-islands-script)).
- *Hits* count executed statements on the line, not executions of the line: two statements on a line count twice.
  Read "hits > 0" as covered.
- `percent` is covered lines over executable lines, over the measured files only.

## Paths

Report paths are relative to `root` and use the canonical path of each file. When a folder is also reachable through
a symlink (a `20` alias of `src`, for example), both resolve to the same canonical path, so the file is measured once,
under the real folder. Every `filename` in the Cobertura file is then relative to the repository, which is what GitLab
needs to match files in the merge request diff.

## Engine differences

Found by running the same fixture app on every engine (see [CONTRIBUTING.md](../CONTRIBUTING.md)):

- **Config format.** Lucee 6 and later read `.CFConfig.json`; Lucee 5 reads `lucee-server.xml`, where the execution log is an
  `<execution-log class="..." bundle-name="..." enabled="true"/>` element. `bin/install-bundle.sh` writes whichever the
  server has.
- **Script component offsets.** In Lucee 5 and 6.0/6.1 the offsets of a script component (a `.cfc` written as
  `component { ... }`) are counted from an internal script-tag wrapper: every offset is 10 characters too large, the length of
  the opening tag. Tag components, templates and `<cfscript>` blocks inside templates are exact, and so is Lucee 6.2 and later.
  Without the correction every executable line of a script component lands one to three lines too low and a line that never
  ran may be missing. `Coverage.cfc` passes the shift (`scriptOffsetShift()`, by Lucee version) to the Java side, which
  applies it to script components only (a `.cfc` with no `<cfcomponent>` or `<cfinterface>` tag).
  The fixture app has a script component with a branch that never runs, and a tag component, so a version that needs
  another value fails the integration test.
- **TestBox on Lucee 5 and 6.0.** With the log on, those engines fail to compile `testbox/system/TestBox.cfc`: a
  `NullPointerException` in ASM's `MethodWriter.visitMaxs`, thrown by the engine's own compiler. An application's pages are
  not affected, and `Coverage.cfc` lists a page that fails this way as skipped. Compiling TestBox before the bundle is installed
  does not help (tried: the run still fails). Use the standalone `Coverage.cfc` path there (see [usage](usage.md)).

## Limits

- **64 KB methods.** With the log on, Lucee emits two to three times the bytecode per statement. A template whose
  `call()` method nears the JVM's 64 KB limit stops compiling ("Method too large"). `Coverage.cfc` lists it as
  `SKIPPED` in `summary.txt` and carries on; the fix is to split the template into includes. One caveat when splitting:
  `<cfimport>` is per template, so every include that uses an imported tag prefix needs its own.
- **Not logged by Lucee, whatever the agent does:** nothing that matters here: the agent logs the `static { }` blocks and the expression defaults of function arguments (literal defaults: only with `defaults=all`).
  With the bundle, the statements of a component outside its functions (`this.x = 1`, `property`, an `if` in the body) are not logged either; the
  [agent](agent.md#the-statements-outside-the-functions-of-a-component) logs them.
- **Line coverage by default.** Branch coverage is opt-in (`level = "full"`) and counts decisions (one `if (a && b)` is one decision), not the parts of an expression (`a && b`, `a ? b : c`); the [design](branch-coverage-design.md#limits) lists what is not a decision. It parses the sources with `astFromPath` (Lucee 7.0.1.100+) or, from Lucee 5.3, with the Java analysis of the bundle or the agent; recording works on every engine. See [usage](usage.md#branch-coverage).
- **Memory.** The recording is a map in the JVM, keyed by file path (or by compiled page for a closure) and source offset, so it grows
  with the number of distinct statements executed, not with the number of requests or of times a file is compiled. A budget bounds it
  anyway, because a mutation run or a server that generates code can execute an endless number of distinct statements: by default about a
  heap/1000 statements, which is about a quarter of the heap at the roughly 250 bytes a statement costs (counter, map entries and cached site), between 250 000 and 10 million. A budget you set cannot ask for more than a quarter of the heap either: `Coverage.maxEntriesCeiling()` is that limit, and a value above it is the ceiling, with a line on stderr (give the JVM more heap to raise it). Past the budget, statements seen for the first time are not
  recorded, the ones already recorded keep counting, and the run says so on stderr and in `summary.txt`
  (`WARNING n hits were not recorded`). Set it with `-Dlucee.coverage.maxEntries=<n>`, the `LUCEE_COVERAGE_MAX_ENTRIES` environment
  variable or `Coverage.setMaxEntries(n)` (0 is the automatic budget); it can change while recording. `Coverage.entries()` and
  `Coverage.droppedHits()` read the figures, and `Coverage.start()` begins again with a full budget. A statement with no room is
  remembered as dropped, so that over budget a hit costs what it costs under it, not a stack walk: on the bench, a flat loop takes
  104 ms over budget and 100 ms under it (it took 2 200 ms before). This holds for the statements Lucee gives an id (the cache is keyed
  by it; all of them, on the engines tested) and whose page class could be found: a statement that has neither is worked out on every hit
  whatever the budget, as before. What is remembered as dropped is bounded (a quarter of the budget, never fewer than 65 536 statements,
  about 100 bytes each, so the recorder holds at most about 1.25 times the budget) and kept in two generations, an approximate LRU with
  nothing to do per hit: new ones go to the recent generation; when it holds half the limit it becomes the older one and the older one is
  forgotten; a statement found in the older generation moves back to the recent one. What is still being hit survives, and if the hot code
  moves the cache follows it within one rotation. Measured on Lucee 7.1, compiling 1 500 generated components in one capture leaves the
  heap, once Lucee's page pool is cleared and the JVM has collected, 0.8 MB above a run without a capture over budget (1 000 counters, 9 120
  dropped hits) and 1.9 MB under budget (7 500 counters): the recorder does not keep compiled pages alive. Lucee itself does not unload
  the classes of pages it compiled, with or without a capture.
- **A file compiled again.** Hits are recorded per path and offset, so a file's hits outlive its compilations. When a page is measured, the
  offsets it does not list are left out of the figures: a statement that an earlier compilation had at a place the loaded page has none is not
  reported, and the hits left out are counted (`Coverage.staleHits()`, and a `WARNING ... recorded hits are not in the figures` line in
  `summary.txt`), so that a statement shape the offset scanner does not know is a visible loss and not a silent one.
  An offset that both compilations list is the same *location*, and keeps what was recorded there: the recorder has no identity of the
  compilation to tell the two apart (a recompiled page can reuse its page source and its statement ids, so nothing on the hit path
  changes), and one file reached through several mappings legitimately has several classes. So, for a measurement of one version of a file,
  start a capture per version (`Coverage.start()` forgets everything), and export the baseline (`offsets.json`) before a mutation run overwrites
  the files, since the compiler also overwrites the class file the statements are read from.
- **Overhead.** Every statement calls the recorder when recording. Use it in test runs, not in production.
