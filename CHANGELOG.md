# Changelog

## 2.0.0 (2026-12-27)

Read the upgrade notes at the end of this section first: line and branch figures move, and one Java method is gone.

### Added

#### What is measured
- **Statements outside the functions of a component** (`this.x = 1`, `variables.x = 1`, `property`, a `<cfset>` or `<cfif>` in a `<cfcomponent>`), agent only. A hit count there is the number of
  instances created, and a child credits its parent's lines. `pseudoconstructor=off` switches it off. See [docs/agent.md](docs/agent.md#the-statements-outside-the-functions-of-a-component).
- **`static { }` blocks**, agent only, counted once per class initialisation (also off with `pseudoconstructor=off`). A block that ran before `begin()` shows 0.
- **Argument defaults that are expressions** (`function f( x = now() )`), agent only: a line with the hits of the evaluations, 0 when no call needed it (a `dump` or `getMetaData` adds none).
  `defaults=all` also covers literal defaults, `defaults=off` none. See [docs/agent.md](docs/agent.md#argument-defaults-that-are-expressions).
- **HTML that starts with `</`** right after a tag or an `#expr#`, or first in a file or a body (`<cfelse></td>`), agent only. `closingtext=off` switches it off. See [docs/agent.md](docs/agent.md#a-text-that-starts-with-).

#### Branch coverage
- **Branches inside expressions** (`and`, `or`, ternary, `?:`), with the agent started with `=expressions`. Arm counts are exact under concurrency (`capabilities().exactCounts`), each thread counting in
  counters of its own: 1 KB per block of 64 jumps a thread went through, until it ends, `stop()` or a new capture. See [docs/agent.md](docs/agent.md#branches-inside-expressions).
- **Branches on Lucee 5.3 to 7.0.1.50**, parsed with the engine's own compiler (1.1.1 asked for 7.0.0.296+). Lucee 8.0 (8.0.0.310) is verified.
- **The analysis runs in Java** by default, about ten times faster; `new Coverage( ..., analysis = "auto" | "java" | "cfml" )`, the CFML components being the reference and the fallback. See [docs/java-analysis.md](docs/java-analysis.md).
- **A `do { } while ()` loop is a decision** (arm `body`).
- **What is not measured is listed** by `getBranchesNotMeasured()`, with a reason, rather than given a wrong figure: for instance most decisions in a `finally`, a `<cfloop condition="a and b">`
  (`string-expression`), an expression with more than 200 logical operators (`expression-too-long`), a page too large for the agent's probes (`not-probed`). See [docs/usage.md](docs/usage.md#asking-for-one-file).

#### Asking for one file
- **`Coverage.cfc`: `capabilities()`, `lines( path )`, `branches( path )`, `partialLines( path )` and `getBranchesNotMeasured( path )`**; also `PageHits.isInstrumented()` and `Coverage.captureId()`. `lines()` throws
  `lucee.coverage.page` for a source that changed since the recording. See [docs/usage.md](docs/usage.md#asking-for-one-file).
  - Decisions carry `spans` with `offset`s, the `arm` a span belongs to, and the tested `condition`.
  - `partialLines()` lists the lines that ran only in part (a one-line closure that was never called).
  - `capabilities()` says what the engine and the installation can do: among others `limits` (what the figures cannot show), `quirks` (what explains a surprising figure) and `astQuirks`. See [docs/usage.md](docs/usage.md#limits-and-quirks).
- **`fileHits( path )` and `recompile( path )`**, for tools that rewrite sources (a mutation tester): the hits of one file, and a forced recompilation, with no page class to give. See
  [docs/usage.md](docs/usage.md#reading-the-hits-of-a-file-without-a-page-class-filehits-and-recompile).

#### Per-request coverage
- **A report for each request**, with `beginRequest( id )` / `endRequest( id )` / `releaseRequest( id )`, or `perRequestAuto( true )` and `currentRequest()`; read it with `forRequest( id )`.
  Global figures are the sum of the requests that ended (`requestsRunning()` says how many still run; `liveGlobalRead( true )` adds them). See [docs/usage.md](docs/usage.md#per-request-coverage).
- **A request does not wait for the `cfthread`s it does not join.** What they run is still credited to it, so its report can grow: `threadsRunning()`, `requestThreadsRunning( id )`, `withThreads( false )`.
  See [docs/usage.md](docs/usage.md#threads-that-outlive-their-request).
- Defaults, each set by a `-Dlucee.coverage.<name>` system property: 256 finished reports (`maxRequests`) kept for 600 s (`requestTtl`), 1024 open explicit requests (`maxLiveRequests`), 100 000 statements per request
  (`maxRequestEntries`, never above `maxEntries`), 256 threads with counters of their own after their request (`maxDetachedThreads`).

#### Tools and packaging
- **Reports from an `offsets.json` recorded elsewhere**: `Coverage.reportFromOffsets( exportPath, outputDir, withBranches )`, or `bin/offsets-to-report.sh` in a throwaway Lucee (Docker, no network). It mounts
  only the source root (`--root`, default the current directory), leaves out a source that changed or is outside it, and then exits with 2. See [docs/usage.md](docs/usage.md#when-the-execution-log-is-not-yours-to-take).
- **A CommandBox module** that starts a Lucee server with the agent and maps `/luceecoverage`. The release attaches `commandbox-lucee-coverage-<version>.zip`; publishing to ForgeBox is by hand. See
  [docs/commandbox.md](docs/commandbox.md).
- **`bin/install-bundle.sh --uninstall`** takes the recorder out and puts the previous execution log back, keeping later changes.
- **A budget for what a capture records** (see the upgrade notes): `Coverage.setMaxEntries( n )`, `entries()`, `droppedHits()`, `staleHits()`. See [docs/usage.md](docs/usage.md#large-runs-the-budget-of-recorded-statements).

### Changed
- **The text between two tags is no longer a statement of the line report.** Whitespace is left out, so closing tags and line breaks are no longer lines and a tag line counts once; a line of HTML is
  reported on the line of its first visible character, so HTML that a `<cfif>` skipped is uncovered. A `#" "#` stays a statement, except where Lucee merges it with the whitespace around it. See
  [docs/usage.md](docs/usage.md#what-a-line-report-contains-tags-islands-script).
- **`report()` and `measure()` list a source that changed since the recording in `skipped`**, instead of putting its hits on the lines of the new source. `recompile( path )` or `begin()` again after editing.
- `analyzeBranches()` returns the decisions sorted by line.
- `offsets.json` has a `crc32` per file and, when not UTF-8, its charset; the summary has `dropped` and `stale` figures.
- Without the bundle or the agent, `new Coverage()` no longer fails; `begin()` throws `lucee.coverage.recorder`.
- `bin/install-bundle.sh` backs up the config before writing it, and warns when it replaces another execution log.
- The recorder does less work per statement. The agent's execution log is now a generated class rather than a reflective proxy (`-Dlucee.coverage.generatedLog=false` brings the proxy back).

### Removed
- **`Coverage.pageHits( pageClass, path, scriptShift )`** (Java).

### Fixed
- Sources that are not plain UTF-8 with line feeds were measured on the wrong lines:
  - a charset from the server's template charset or `pageencoding` is now the one the engine used (one it cannot tell is assumed, with a warning);
  - a UTF-16 file with a byte order mark was reported on its first line only;
  - a file with carriage returns alone as line ends was one line, so it read 100% if anything ran;
  - a file with a UTF-8 byte order mark was one character off.
- A `.cfs` file was reported on the wrong lines on Lucee 6.0 and later.
- A folder reachable through several Lucee mappings was under-counted, with no error.
- Hits recorded by an earlier compilation of a file, at offsets the current page does not have, are no longer reported; they are counted (`staleHits()`, a `WARNING` in `summary.txt`).
- A page with a loop or a `try` in a `finally` no longer fails to compile with the agent (`freshlabels=off` restores Lucee's behaviour). The bundle cannot fix it.
- The agent on Lucee 7.0.0.294 to 7.0.2.97: CFML could not call `Coverage` (`NoClassDefFoundError`).
- The recorder no longer keeps a dropped Lucee class loader from being collected.
- `Coverage` with `source = ""` measured nothing, and `root = "/"` did not work.
- Branches: an `else if` whose condition starts on a later line is reported on the line of its `if`; a decision outside the functions of a component that Lucee does not log is listed as
  `pseudo-constructor` instead of showing arms that never ran.
- TestBox 7.3: `bin/patch-testbox.sh` and the generator work with it (its code browser still fails on Lucee, Ortus-Solutions/TestBox#246).

### Upgrade notes
- **Update the jar and `cfml/` together, then restart Lucee**: the new `Coverage.cfc` throws `lucee.coverage.recorder` on an older jar.
- **Start from an empty compiled-class cache** (`cfclasses`): a page compiled earlier lacks the new log calls.
- **`Coverage.pageHits()` is removed.** Use `Coverage.fileHits( path )`, or `Coverage.pageHitsOf( [ pageClass ], path, scriptShift )` from Java.
- **Expect new figures, and reset CI thresholds** on the first run:
  - fewer lines in templates (closing tags, line breaks), and skipped HTML is now uncovered;
  - with the agent, more lines: component bodies, `static` blocks, argument defaults that are expressions, HTML that starts with `</`;
  - files concerned by the fixes above (charset, line ends, `.cfs`, several mappings) change;
  - with `level = "full"`, do-while loops add decisions, and decisions Lucee does not log are no longer counted.
- **The agent rewrites more of Lucee** than in 1.1.1. Each new measurement has its switch: `pseudoconstructor=off`, `defaults=off`, `closingtext=off`, `freshlabels=off`.
  The new calls make pages bigger: a very large page (in the order of 20 000 logged statements) can pass the JVM's class limit; `closingtext=off` or `exclude` helps.
- **A capture is now bounded**: heap/1000 distinct statements by default, between 250 000 and 10 million. Past it, new statements are not recorded and `summary.txt` says
  `WARNING n hits were not recorded`. Raise it with `-Dlucee.coverage.maxEntries=<n>` or `LUCEE_COVERAGE_MAX_ENTRIES` (capped at about a quarter of the heap).
- **A source edited during or after a run is skipped** by `report()` and `measure()` (see Changed).

## 1.1.1 (2026-12-18)

### Fixed
- Lucee 7: a page recompiled while its previous version is loaded (class `a_cfc$cf$1`) no longer fails the report with "no class bytes": its statements are read from the compiler's `a_cfc$cf.class`. ([#20](https://github.com/xdecock/lucee-coverage/issues/20))

## 1.1.0 (2026-12-17)

### Added
- **Branch coverage** (decision level), opt-in: `new Coverage(..., level = "full")`, or `report(outputDir, withOffsets, withBranches)`. Branch figures go to
  `cobertura.xml` (`condition-coverage`), `summary.txt` and `index.html`. It parses the sources with Lucee 7.0.0.296+; recording works on every engine.
  `Coverage.cfc` gains `level`, `prepareBranches()`, `preparedFiles()` and `analyzeBranches()`; `write()` takes `unanalysed`.
- `report(outputDir, true)` exports `offsets.json` (statement offsets and hits) for other tools.
- **Agent: instrument only the folders you name**: `-javaagent:lucee-coverage-agent.jar=include=/app/src,exclude=/app/src/vendor`. Pages outside the folders
  are compiled without the log calls. Changing the options needs an empty class cache. See [docs/agent.md](docs/agent.md).
- Unit tests (JUnit 5) and a JaCoCo report; CI runs them. Branch coverage checks run in CI on Lucee 7.1 and, as a join, on every engine.
- MIT license.
- Releases ship a CycloneDX SBOM, `SHA256SUMS` and a signed build provenance (`gh attestation verify`). CI actions are pinned to commit SHAs and the test image to a digest.

### Changed
- With `level = "full"`, `begin()` parses the sources in a background thread while the tests run, so the report does not wait for it. The prepared
  parse is reused only when the file's modification time and size are unchanged.
- Faster recording: where a statement is recorded is worked out once, not on every hit. `cobertura.xml` is built with a `StringBuilder`.

### Fixed
- A statement of a closure is credited to the file that defines it, not to the file that calls it.
- A hit that began before `Coverage.start()` can no longer reach the counters of the next capture (a reset swaps the whole recorded state).
- A hit is not lost, and a failure is not cached, when a page's compiled class cannot be loaded.
- A script component that mentions `<cfcomponent>` in a comment or a string is no longer given line numbers shifted by 10 characters on Lucee 5 to 6.1.
- `Coverage.cfc` measures `.cfm`, `.cfml`, `.cfc` and `.cfs`, not every `*.cf?` (it matched `.cfg` and missed `.cfml`).
- A hit can no longer fail the request in bundle mode, and the agent keeps requests going on a Lucee it does not understand.
- The agent warns on an unknown or malformed option, and when its filter fails.

### Upgrade notes
- Java 11 or later is required (the jars always were compiled for it).
- Start from an empty compiled-class cache when you add, remove or change the agent's `include`/`exclude`.

## 1.0.0
First release: line coverage from Lucee's execution log, as an OSGi bundle or a Java agent; `Coverage.cfc`, the TestBox generator, Cobertura, summary and HTML reports.




