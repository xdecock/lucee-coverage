# Using it in CI

The recipes below are written for GitLab CI and carry over to any CI that can start a CommandBox server.

## Development and CI only

The agent and the bundle are for development and CI, not for a production server: the agent replaces any execution log configured for the JVM, adds its packages to the OSGi boot delegation (any bundle on that JVM can then call the
coverage classes) and instruments every page; the bundle takes the server's execution log and records every statement of every request. Do not enable them on a production server. The calls that read a file or an export
(`fileHits`, `recompile`, `reportFromOffsets`) take paths chosen by your own tooling, not request input.

## 1. Get the release

Download `lucee-coverage-<version>.zip` and `SHA256SUMS` from the GitHub Releases page, verify the zip, then unzip it. Keep the file's name: it is the
one `SHA256SUMS` lists.

```sh
version=<version>   # without the v
url="https://github.com/xdecock/lucee-coverage/releases/download/v${version}"
curl --fail --location -O "${url}/lucee-coverage-${version}.zip" -O "${url}/SHA256SUMS" &&
  sha256sum -c --ignore-missing SHA256SUMS &&
  unzip -q "lucee-coverage-${version}.zip" -d lucee-coverage
```

`SHA256SUMS` comes from the same place as the zip, so it catches a damaged download, not a replaced release. The signed build provenance does:
`gh attestation verify "lucee-coverage-${version}.zip" --repo xdecock/lucee-coverage` (needs `gh`; add it to the chain before `unzip`).

On a CommandBox server there is also a module that adds the agent for you: see [commandbox.md](commandbox.md).

## 2. Install the bundle in the server

(Or skip this step and start the server with the Java agent instead: [docs/agent.md](agent.md).)

Lucee reads its execution log at startup, and the first start is what creates the server config the bundle is merged
into. So: start, stop, install, start.

```sh
box server start name=myserver ...
box server stop  name=myserver
bash lucee-coverage/bin/install-bundle.sh myserver      # copies the jar, merges lucee-config.json (needs jq)
box server start name=myserver ...
```

The bundle works on Lucee 5.3 and 5.4 as well as on 6 and later (recorder, stale-source rule, per-request coverage, `fileHits` and `recompile`, a folder reached through two mappings: verified on 5.3 and 5.4). What differs is where Lucee keeps its configuration:
Lucee 6 and later read `.CFConfig.json`, which `install-bundle.sh` merges `lucee-config.json` into; Lucee 5 ignores that file and reads `lucee-server.xml`, where the script writes
`<execution-log class="io.github.xdecock.luceecoverage.LineRecorder" bundle-name="io.github.xdecock.luceecoverage" enabled="true"/>` (it picks the format by the file it finds). Only the TestBox generator is out on Lucee 5 (below).

Check the server log for `loaded ExecutionLog class io.github.xdecock.luceecoverage.LineRecorder`. If it is absent, the bundle
is not loaded and every report will be empty.

## 3. Unit tests with TestBox

With the agent on any Lucee from 5.3; with the bundle on Lucee 6.1 and later only: on Lucee 5 and 6.0 the engine cannot compile TestBox with the execution log
the bundle turns on (a `try` inside a `finally` of `TestBox.cfc`, see `log-compile-failure`), so measure the run with the agent or with the endpoint of step 4 instead (it needs no TestBox).

TestBox's own coverage only knows FusionReactor's agent. `bin/patch-testbox.sh` adds one option to the installed
TestBox (`options.coverage.generator`); run it after `box install`, it is safe to repeat and fails if TestBox no longer
has the line it patches:

```sh
bash lucee-coverage/bin/patch-testbox.sh testbox
```

Then, in the runner (`this.mappings["/luceecoverage"]` must point at the release's `cfml/` folder):

```cfml
coverageOptions = {
    enabled:       true,
    generator:     "luceecoverage.TestBoxCoverageGenerator",
    pathToCapture: expandPath("/path/to/project"),     // the root the report paths are relative to
    mapping:       "/app",                             // a mapping to <root>/<source>
    source:        "src",
    whitelist:     "src/",
    blacklist:     "src/lib/,src/modules/",
    sonarQube:     { XMLOutputPath: outputDir & "/sonarqube.xml" },
    browser:       { outputDir: outputDir & "/browser" }   // HTML code browser; "" skips it (it is large)
};
directoryCreate(outputDir, true, true);                // TestBox writes its files but not their folder
testbox = new testbox.system.TestBox(options = { coverage: coverageOptions }, bundles = "...");
results = testbox.run(reporter = "junit");
```

**One folder, several mappings.** Lucee compiles a page once for each mapping that reaches it (an application mapping, the webroot's mapping `/`, a server mapping), and the agent
records the statements of a component that others inherit from, or a closure run on behalf of another file, on the page class of the mapping the code ran through. `Coverage.cfc` reads the
page through `mapping`, and also through every other mapping of the request (the application's, the server's, the component and custom tag ones) whose folder contains the file and
that already holds a loaded page for it, and adds what the recorder has for each class. So `/testbox/system` and `/app_root/testbox/system` give the same figures. A file read from several
classes has `mappings` in its entry (the virtual paths, `mapping` first). Classes that do not list the same statements (a file edited between two loads that Lucee kept both of: Lucee 5.3)
are not guessed at: the file is in `skipped` with that reason.

TestBox writes the SonarQube file and the code browser. For a Cobertura file, ask `Coverage.cfc` for the same data:

```cfml
if (!testbox.getResult().getCoverageEnabled()) {
    throw("Coverage was requested but TestBox did not enable it");   // otherwise it silently runs without
}
coverage = new luceecoverage.Coverage(root = root, mapping = "/app", source = "src", exclude = ["src/lib/", "src/modules/"]);
coverage.write(coverage.filesFromQuery(testbox.getResult().getCoverageData().qryData), request.coverageSkipped ?: [], outputDir);
```

## 4. Smoke tests and Cypress: record from outside

There is no TestBox in a Cypress run, and a smoke run calls the application over HTTP. Both are measured the same way:
a small endpoint on the server starts the recording and writes the report, and the job calls it.

```cfml
// coverage.cfm, on the same server (keep it out of what you deploy)
param name="url.action" default="";
param name="url.outputDir" default="/path/to/project/coverage";
try {
    coverage = new luceecoverage.Coverage(root = "/path/to/project", mapping = "/app", source = "src");
    if (url.action == "begin") { coverage.begin(); writeOutput("recording"); }
    else if (url.action == "report") { writeOutput("Total coverage: #numberFormat(coverage.report(url.outputDir).percent, '0.00')#%"); }
} catch (any e) {
    cfheader(statusCode = 500);                        // the job prints this: it is the only place the error can be read
    writeOutput("#e.type#: #e.message# #e.detail#");
}
```

```yaml
# .gitlab-ci.yml
smoke_tests:
  before_script:
    - ... start the server, install the bundle (step 2) ...
    - curl -sf "http://127.0.0.1:8123/coverage.cfm?action=begin"
  script:
    - |
      tests=0
      run-the-tests || tests=$?
      # Before the script ends: see below.
      status=$(curl -s -m 1800 -o /tmp/coverage.txt -w '%{http_code}' "http://127.0.0.1:8123/coverage.cfm?action=report&outputDir=${CI_PROJECT_DIR}/coverage")
      echo "coverage report: HTTP ${status}"; head -c 2000 /tmp/coverage.txt
      exit ${tests}                                     # the job still fails when the tests fail
```

**Request the report in `script`, not in `after_script`.** On our runner the server started in `before_script` is gone
by `after_script` (curl answers `HTTP 000`). Request it at the end of `script`, and exit with the tests' own status so a
failing run is still reported and still fails. Report generation compiles every template of the measured folder: it
took about seven seconds for 1,049 templates in our CI, so leave `-m` generous.

## 5. GitLab artifacts

```yaml
  coverage: '/Total coverage: (\d+\.\d+)%/'            # the percentage shown on the job; printed by summary.txt / the endpoint
  artifacts:
    when: always                                       # the report matters when tests fail too
    paths: [coverage/]
    reports:
      coverage_report:
        coverage_format: cobertura
        path: coverage/cobertura.xml
```

A job has a single `artifacts` block: if it already extends a template that sets one, repeat its paths. Each job
publishes its own report. When several jobs report (unit, smoke, Cypress), check in a merge request that a line covered
by only one of them shows as covered in the diff; if your GitLab does not add the reports up, sum the hits per file and
line of the `cobertura.xml` files in a final job and publish that one instead.

## Offsets for other tools

`report(outputDir, withOffsets = true)` (or `write(..., withOffsets = true)`) also writes `offsets.json`: for every measured
file, every statement Lucee can report and how many times it ran, keyed by source offset. It is the data behind the line
figures, for tools that need statements rather than lines (for instance a branch analysis that joins them with a parse
of the source).

```json
{"version": 1, "lucee": "5.3.12.1", "root": "/path/to/project",
 "files": {"src/Calc.cfc": {"path": "/path/to/project/src/Calc.cfc", "offsets": {"65": 1, "92": 1, "142": 0, "171": 0}}}}
```

- Each file has a `crc32` of the source it was recorded from (read when its first statement was recorded; a quick checksum, only there to tell that a file changed). The reports
  built from an export (see below) leave out a file whose source no longer has that checksum, and say so.
- Offsets count characters of the source file, in source order, and are those of the file itself: the script-component
  shift of Lucee 5 and 6.0/6.1 is already removed, so the same file gives the same offsets on every engine.
- A statement that never ran is listed with `0`; a template no one ran is listed with every offset at `0`.
- Files that came from TestBox's coverage query (`filesFromQuery`) have no offsets and are not in the file.
- When the agent runs with `expressions`, a file also has `jumps`: the conditional jumps of its compiled page in code order (`line`, `opcode`, `fall`, `taken`), for the branches inside expressions.
- It is off by default: the other reports do not change.

### When the execution log is not yours to take

Lucee has one execution log per instance, and this tool is one (the bundle sets it in the configuration, the agent replaces
the factory the configuration returns, see [the agent](agent.md#how-it-works)). On a server where another tool needs the same hook
(a debugger, an APM agent: check whether yours does), or that you cannot restart with a flag, record somewhere else and
bring the data back. The offsets are what make that possible: they count characters of the source file, with the script-component
shift of Lucee 5 and 6.0/6.1 already removed, so the same file gives the same offsets on every engine (`test/branches/engines.sh` records the
fixtures on Lucee 5.3 to 8.0 and the analysis of the eight exports is identical).

1. **Record on a throwaway Lucee** that runs the same sources: a container with the project mounted at the path the report should
   show (the `path` of a file in `offsets.json` is where it is read again), with the bundle or the agent, and the tests or the
   smoke run of the CI job. Any engine of the matrix will do, whatever the server you care about runs.
2. **Write the offsets**: `report(outputDir, withOffsets = true)`. With the agent started with `expressions`, the file also carries
   the `jumps` of the expressions (`test/branches/expressions-engines.sh` is the example, on the eight engines).
3. **Write the reports where the parser is** (Lucee 7.0.0.296+, with the same sources at the `path` of the export):

   ```sh
   bin/offsets-to-report.sh offsets.json coverage/            # cobertura.xml, summary.txt, index.html (with branches)
   bin/offsets-to-report.sh offsets.json coverage/ --no-branches
   bin/offsets-to-report.sh offsets.json coverage/ --root /path/to/project   # when not run from the project folder
   ```

   The export is data from elsewhere, so it does not choose what is mounted: you do. `--root <dir>` is the folder of the sources (default: the current
   directory); give the `root` of the export, to which the paths of the report are relative. That folder, and no other, is mounted. A source of the export
   that is not under it (after symlinks) is left out and listed as `SKIPPED`. `/`, your home folder and the folders that hold it are refused, and so are
   names with a control character or a `:`.

   It starts a throwaway Lucee 7.1 in Docker (pinned by digest; `IMAGE=` for another one, laid out as the `lucee/lucee` images are) with no network, mounts that folder read-only at the same place,
   and calls `Coverage.reportFromOffsets(exportPath, outputDir, withBranches)`, which you can call yourself on any Lucee: it needs no
   recorder, only the export and the sources. A source whose canonical path is not under the `root` of the `Coverage` instance (a path elsewhere, `..` out of it, a link out) is not read and is listed in `skipped` ("outside the root"). The figures are those `report()` writes for a run (the test `test/branches/run.sh` checks that
   they are identical), and the paths in the report are relative to the `root` of the export.

What this gives, and what it does not:

- The figures are those of **the run you recorded**, not of the traffic of the server that has the other tool. It is a way to measure
  your tests, not production.
- The sources must be byte for byte the ones of the recording (same checkout, same line endings and encoding), or the offsets
  point at other statements. The export has a CRC-32 of each source: a file that does not match (or is not there) is left out of the
  report, listed as `SKIPPED` in `summary.txt`, and `offsets-to-report.sh` exits with 2 after writing the rest. An export made before
  this check has no checksum and is taken as it is.
- With an engine before 7.1, the jumps of expressions are only partly usable: a statement that Lucee compiled with jumps this tool does not
  know is left out (see [the agent](agent.md#branches-inside-expressions)), never counted wrongly.

## Branch coverage

Supported Lucee: 7.1 and 8.0 (8.0.0.310 verified, same results as 7.1): statements and expressions. 7.0 is partial (see below). On **Lucee 5.3 to 7.0.1.50** (no `astFromPath`, or on 7.0.0.296 to 7.0.1.50 an `astFromPath` whose tree has no usable positions: `capabilities().parser` is `compiler`) the sources are parsed with the engine's own compiler: the decisions of the **statements** (5.3.12.1, 5.4.8.2, 6.0.4.10, 6.1.2.47, 6.2.9.4 with the agent, 7.0.0.294 and 5.3 in bundle mode, verified: the same decisions and counts as 7.1 on the fixtures) and, with the agent started with `=expressions`, the branches inside expressions (`&&`, `||`, `?:`, ternary) with their spans, as on 7.1 (5.3 to 6.2 verified: 99 % of the decisions of the fixtures and 89 to 98 % of TestBox's, with the figures of 7.1, the others reported not measured; on 7.0.0.294, 296, 297, 395, 7.0.1.0 and 7.0.1.50 the fixtures give the same listing as 6.2: 398 of the 399 decisions `&&` / `||` / ternary / `?:` of the 7.1 listing, the one left out is a `return` in the `try` of a `try` / `finally`), see [java-analysis.md](java-analysis.md#engines-without-astfrompath). In bundle mode (no jump probes) there are no expressions on any engine.

Coverage has two levels, chosen when you create `Coverage`: `level = "line"` (the default) and `level = "full"`, which adds the
branch figures. Recording is the same at both, so the level only decides what `report()` does at the end:

```cfml
coverage = new luceecoverage.Coverage(root = root, mapping = "/root", source = "src", level = "full");
```

`full` analyses every source. The analysis is done in Java (`BranchAnalysis`, in the bundle and the agent) when the engine can parse from Java, which is
the case of Lucee 5.3 and later (`astFromPath` from 7.0.1.100, the engine's own compiler before): over TestBox's 163-file `system/` folder it took about 1 s where the CFML components (`Decisions.cfc`, `Expressions.cfc`, ...) took 7 s or more
(see [java-analysis.md](java-analysis.md)); the answers are the same. `new Coverage(..., analysis = "cfml")` keeps the CFML components, `"java"` insists on the Java one
(`lucee.coverage.analysis` when it is not available), the default `"auto"` picks Java when it can. `begin()` starts a
thread that loads the pages and parses them while the tests run, and `report()` (or `analyzeBranches()`) waits for it and only counts the
arms of each decision, which is quick: on TestBox's `system/` folder (90 files) the analysis after a 10 second run took 27 to 65 ms instead of
3.8 s. A file the thread did not reach, or whose statements changed, is parsed at report time. Without time between `begin()` and
`report()` there is nothing to hide the parse behind, and it costs what it did. Keep `line` where the report time matters. `init()` throws `lucee.coverage.branches` when the sources cannot be parsed (an engine without `astFromPath` and the Java analysis not in the bundle or agent, or `analysis = "cfml"` there)
rather than letting the run record and fail afterwards. `report(outputDir, withOffsets, withBranches)` follows the level unless the call
passes `withBranches` itself.

`report(outputDir, withOffsets = false, withBranches = true)` adds branch figures: for every decision (`if`/`else if`/`else`,
`switch`, loops, `catch`, script and tag forms) how many of its arms ran. It parses the sources, so it needs **Lucee
7.0.0.296 or later** (`astFromPath()`) or the Java analysis of the bundle or the agent on Lucee 5.3 and later (the engine's compiler); where neither can parse it throws before the recording is stopped, so nothing is lost.
`offsets.json` is the data to analyse elsewhere (`Coverage.cfc`'s analysis on a Lucee 7.1+; there is no ready-made
script for it yet, `test/branches/join.cfm` is the example).

The ternaries, `&&`, `||` and `?:` inside expressions are added when the agent runs with the `expressions` argument (see
[the agent](agent.md#branches-inside-expressions)); otherwise only statements are decisions.

With the two steps, keep what `analyzeBranches()` returns (the files it could not analyse) and hand it to `write()`, or those
files vanish from the branch totals without a trace:

```cfml
result = coverage.measure();
unanalysed = coverage.analyzeBranches(result.files);
coverage.write(result.files, result.skipped, outputDir, true, false, unanalysed);
```

- `cobertura.xml`: a line with a decision gets `branch="true"` and `condition-coverage="50% (1/2)"` (and one `<condition>` per
  arm); `branch-rate`, `branches-covered` and `branches-valid` are filled in. `summary.txt` and `index.html` show the branch totals.
- An arm is one branch: `then`/`else`, each `case`/`default`, a loop body, each `catch`. An arm with nothing to count (an empty
  `else {}`) is left out, not counted as uncovered. A loop counts as one branch, "the body ran at least once".
- A line that only holds an `else if` is added to the lines as executable (hits: how often the `else if` was reached), so that
  its branches have a line to hang from. That is the one change to the line figures.
- Files that could not be analysed are listed in `summary.txt` (`BRANCHES NOT ANALYSED`); they are never silently left out.
- Without `withBranches` nothing changes: the reports are what they were.
- Only decisions are counted, not the parts of an expression (`a && b`, `a ? b : c`): see the
  [design](branch-coverage-design.md#limits).

## Asking for one file

A tool that reads the analysis file by file (TestBox's coverage provider, a code browser) does not need `measure()` and `analyzeBranches()` over the
whole folder. After the capture (`stop()`), `Coverage` answers for one file, loading the page itself (no page class, no script offset shift), and
keeps each answer until the next `start()` (`Coverage.captureId()` changes), whether or not `report()` or `measure()` ran before. `path` is the canonical
absolute path of a source under the root and source folder given to `init()`.

| call | answer |
|---|---|
| `capabilities()` | `{apiVersion: 1, branches, expressions, spans, exactCounts, lucee, astFromPath, parser, analysis, pseudoConstructorLogged, partialLines, offsets, version, expressionsReason, recorder, limits, quirks, astQuirks, perRequest, perRequestAuto, recorderProfile, offsetUnit, fileHits, recompile}`. `perRequest` and `perRequestAuto` (additive, absent means false): per-request coverage is available, see [Per-request coverage](#per-request-coverage). `recorderProfile` (additive, absent means `"java"`) is `"java"` here; `offsetUnit` (additive, absent means `"utf16"`) is `"utf16"` here: the unit of every `offset` and of `column` in spans, conditions and `fileHits` keys (another engine may say `"codepoint"`); `fileHits` and `recompile` (additive booleans, absent means `false`) say that `Coverage.fileHits(path)` and `Coverage.recompile(path)` exist and work on this engine, see [reading the hits of a file](#reading-the-hits-of-a-file-without-a-page-class-filehits-and-recompile). `branches`: the sources can be parsed (`astFromPath` with usable positions, Lucee 7.0.1.100+, or on Lucee 5.3 to 7.0.1.50 the Java analysis with the engine's compiler; known before a capture). `parser` (informational, additive): where the tree comes from, `"compiler"`, `"astFromPath"` or `"none"` (`branches` is false). `expressions`: the agent counts the jumps (`Coverage.countsJumps()`), so `and`, `or`, `ternary` and `elvis` decisions exist; a fact of the running JVM, not to be cached across runs. `spans`: the decisions carry spans. `exactCounts`: the counts of expression arms are exact under concurrency, each thread counting in counters of its own; `false` where nothing counts them (the bundle, an agent without `=expressions`) and for a recorder that predates this, whose counts may then be low (`hits > 0` is exact either way). `pseudoConstructorLogged` (informational, additive): `true` when the running agent logs the statements of a component outside its functions (`this.x = 1`, `variables.x = 1`, `property`, a `cfset` or `if` in the body: see [the agent](agent.md#the-statements-outside-the-functions-of-a-component)), so that `lines()` lists them; `false` for the bundle, for an agent started with `pseudoconstructor=off`, for an engine whose compiler the agent did not recognise, and for an agent that predates it (a consumer that does not find the field reads `false`). `lucee`, `astFromPath`, `analysis`, `version` and `expressionsReason` are informational and optional: `version` is the build version of lucee-coverage, `expressionsReason` is `""` when `expressions` is true and otherwise `agent-not-started-with-expressions` (the agent runs without `=expressions`), `bundle-mode` (the bundle has no jump probes), `no-agent` or `engine-without-ast` (no usable parse: neither `astFromPath` nor the engine's compiler can be reached; on Lucee 5.3 to 7.0.1.50 the compiler parses, so it is not that reason there); and the engine's version string, whether the engine has `astFromPath` (not a promise that its tree is the one used: see `parser`), and the implementation this instance runs (`"java"` or `"cfml"`, `auto` resolved when `Coverage.cfc` was created). On Lucee 5.3 to 7.0.1.50 `expressions`, `spans` and `offsets` are true like on 7.1 (`expressions` with the agent started with `=expressions`: else `agent-not-started-with-expressions`), `parser` is `compiler`, `limits` is `["try-finally-return"]` and `analysis` is `java` (`astFromPath` is false before 7.0.0.296, true on 7.0.0.296 to 7.0.1.50: it is there, its tree is not used). `recorder`, `limits`, `quirks` and `astQuirks` are additive too: see [how capabilities() finds out](#how-capabilities-finds-out), [limits and quirks](#limits-and-quirks) and [astQuirks](#astquirks-the-position-quirks-of-the-engines-ast). |
| `lines(path)` | struct, line number (as a string) -> hits: exactly the executable lines, 0 when never run. A line with a decision but no statement of its own is a key too. With the agent (`pseudoConstructorLogged`) the statements of a component outside its functions are lines: their hits are the number of instances created (a child that `extends` a parent credits the parent's lines too), not comparable with the hits of a function's line; `static { }` blocks are lines with the agent (once per class initialisation: see [the agent](agent.md#the-statements-outside-the-functions-of-a-component); never with the bundle), and so is the default of an argument that is an expression (`function f( a = now() )`: [the agent](agent.md#argument-defaults-that-are-expressions); a literal default and the bundle's pages have no line). Empty for a page that was not instrumented. Throws `lucee.coverage.page` when the page cannot be loaded, and **when the source is not the one that was recorded** (its CRC-32 differs: checked at each call; it used to answer the recorded lines), see [the stale-source rule](#asking-for-one-file). |
| `branches(path)` | array of decisions, sorted by line then by where the first span starts (decisions of statements and of expressions interleaved). `[]`, never an error, when the file cannot be analysed, when the engine cannot parse, and when the source is not the one that was recorded (its CRC-32 differs: checked at each call; the file is then `stale-source` in `getBranchesNotMeasured()`). A file that never ran gives its decisions with 0 hits. |
| `getBranchesNotMeasured(path)` | array of `{line, reason}`: what the analysis left out, so that an absent decision is not read as "no branch". `[{line: 1, reason: "stale-source"}]` for a file whose source changed since the recording (it used to be `[]`). |
| `partialLines(path)` | array of `{line, reason, statements, notRun}`: the lines `lines()` reports as run where a statement that starts on the same line did not, see [partial lines](#partial-lines). `[]` when there is none. |

#### How capabilities() finds out

`capabilities()` asks the engine, it does not read a version number: a feature is tested where it can be tested safely, and a version cutoff is
only in the messages, except the limit `try-finally-return` and the `quirks`, which tell how a build compiles and are a table of builds (below); the one exception to the table is the quirk `static-blocks-unlogged`, which the first `capabilities()` of a JVM with a recorder finds out by running a small component in a request of its own (in no capture). Nothing is cached across engines; each `Coverage` finds it out once (the probe parses a 50-byte component of its own from the temp folder).

| field | rule | kind |
|---|---|---|
| `branches` | `true` where the statements are parsed by the engine's compiler (no `astFromPath`: Lucee 5.3 to 7.0.0.295; or an `astFromPath` whose tree is not usable, below), and where `astFromPath` gives a tree the analysis can use: the engine parses a probe component (`b ? 1 : 2`) and its root has a position, is not wrapped in a `cfscript` tag, and the ternary has offsets. That is the case from Lucee 7.0.1.100; not for 7.0.0.296 to 7.0.1.50 (7.0.0.296: a `BlockStatement` root without positions; 7.0.0.395: a `cfscript` tag as long as the file in front of the component; 7.0.1.0 and 7.0.1.50 the same: the probe says), which are parsed by the engine's compiler instead, as the builds before. | feature |
| `parser` | `"compiler"` where the tree is the engine's compiler's (the rule of `branches` above: no `astFromPath`, or a probe without positions, and the compiler can be reached), `"astFromPath"` where `astFromPath` has the positions, `"none"` where `branches` is false. Informational and additive: it tells which tree `astFromPath: true` stands for on Lucee 7.0.0.296 to 7.0.1.50 | feature |
| `offsets` | the same as `spans`: `true` where the analysis has a tree with positions: `astFromPath`'s and, on Lucee 5.3 to 7.0.1.50, the engine's compiler tree (checked on Lucee 5.3 to 6.2 and 7.0.0.294 to 7.0.1.50: the same spans, conditions and offsets as 7.1 on the fixtures; text by offsets equals text by line and column on every one); `false` where `branches` is false | feature |
| `spans`, `expressions` | `false` where `branches` is false (no usable tree); `expressions` also needs the agent with `=expressions` (a fact of the JVM). Lucee 5.3 to 7.0.1.50 (compiler tree) have both, with the agent started with `=expressions` | feature |
| `recorder` | `"ok"`, `"absent"` (neither the bundle nor the agent is loaded) or `"blocked"`: the class is there but the pages of the engine cannot load it, so the first call fails with `NoClassDefFoundError`. `Coverage.cfc` makes that call at `init()`; `begin()` then throws `lucee.coverage.engine` with the reason (it does not crash with the raw error), and `expressionsReason` is `recorder-blocked`. This was the agent on Lucee 7.0.0.294 to 7.0.2.97 before it set the framework's boot delegation (see [the agent](agent.md)); a current agent jar does not give it, so it only shows with an older jar (the bundle works from 7.0.1.100) | feature (the cutoff is in the message only) |
| `limits` | an array of fixed words, empty when none: what the figures cannot show, see [limits and quirks](#limits-and-quirks). `ternary-spans` is a feature test (the probe compares the consequent and the alternate of a ternary); `try-finally-return` is a table of builds (Lucee before 7.1.2.81, where `branches` is true) | feature (`ternary-spans`), table of builds (`try-finally-return`) |
| `quirks` | an array of fixed words, empty when none (and absent from an older build: read it as `[]`): what the engine does that explains a surprising figure without making one wrong, see [limits and quirks](#limits-and-quirks). Informational and additive. A table of builds (the version string of the engine), except `static-blocks-unlogged`, which is found by running a probe (the word is absent where the block's statements are logged, see [limits and quirks](#limits-and-quirks)) | table of builds, feature test (`static-blocks-unlogged`) |
| `astQuirks` | an array of labels, sorted, empty when none was found (a quirk that is absent or unknown is left out), and **absent** when the probe could not run (`branches` is false, no tree). Optional and additive: see [astQuirks](#astquirks-the-position-quirks-of-the-engines-ast). Informational: it explains the extent of an AST node, no figure is wrong because of it | feature test (the AST probe, no version number) |
| `exactCounts`, `lucee`, `astFromPath`, `analysis`, `version`, `expressionsReason`, `apiVersion` | unchanged | |

#### Limits and quirks

Two additive arrays of fixed words (lowercase, kebab-case, sorted; `apiVersion` stays 1). A consumer ignores a word it does not know, shows it as text at most, and reads an absent field as `[]`.

- **`limits`: something the figures cannot show.** A decision or a line is not measured, or measured differently. A word is a reason to read `getBranchesNotMeasured()`.
- **`quirks`: how the engine behaves.** It explains a surprising figure (a line that is never there, a total that differs between engines) but no figure of the report is wrong because of it. A consumer may show the words next to the report, or account for them; it never has to.

`limits`:

| word | engines | what to expect | what to do |
|---|---|---|---|
| `ternary-spans` | Lucee 7.0.1.100 to 7.1.2.129 (`parser` `astFromPath`; found by the probe, LDEV-5977) | a ternary has no spans, and a statement whose ternary holds an `&&`, `\|\|`, `?:` or another ternary is left out (`jump-count-mismatch`) | read `getBranchesNotMeasured()`; select by statement hits on those lines |
| `try-finally-return` | Lucee 5.3 to 7.1.2.80 (every build before 7.1.2.81 where `branches` is true: `parser` `compiler`, and `astFromPath` 7.0.1.100 and later; the same shape on all of them) | with `=expressions`, the decisions of an expression (`a ? b : c`, `&&`, `\|\|`, `?:`) in a `return` in the `try` of a `try` / `finally` are not measured: the compiler numbers the abort check of the `try` body's handler with the line of the body's last statement (the `return`), where 7.1.2.81 and later number it with the `finally`, so the line has one jump more than the model expects. Listed by `getBranchesNotMeasured()` as `jump-count-mismatch` (fixture `Fin.cfc` line 30); no other figure changes | show the lines of `getBranchesNotMeasured()` as not measured; select by statement hits there |

`quirks`:

| word | engines | what to expect | what to do |
|---|---|---|---|
| `constant-output-merged` | every Lucee where the execution probe finds it, and any engine where the probe could not tell | inside `cfoutput`, the engine's parser makes one statement of consecutive literal text and constant expressions (`#"a"#`, `#''#`, `#" "#`): the lines after the first have no statement, so they are neither covered nor uncovered. A statement that is only whitespace (`#" "#` alone between tags) is left out altogether, as the layout between two tags is (example below) | nothing: these expressions cannot fail or branch. Where the line must show, use an expression that is not a constant, or `writeOutput()` in script |
| `default-arguments-unlogged` | every Lucee (checked on 5.3, 7.1 and 8.0), unless the execution probe saw the literal default of its control logged: only an agent started with `defaults=all` does | the default value of an argument that is a literal (`function f( a = 1 )`) is evaluated outside any statement: it has no line, even when it is alone on its line. With the agent, an expression default (`function f( a = g() )`) is logged by default (a statement of its own, executable) and a literal one is not; the bundle logs none | nothing: a line that is not in `lines()` is not executable, not uncovered |
| `do-statement-logged` | Lucee before 7.1.2.81 (checked on 5.3, 6.0, 6.1, 6.2, 7.0, 7.0.0.294, 7.0.1.100, 7.1.0.0, 7.1.0.100, 7.1.2.0, 7.1.2.80: all list it; 7.1.2.81 and later, 8.0: none) | the `do {` line of a `do { } while ( )` is an executable line of its own, so a script with a do-while has one more line (and one more uncovered line when the loop never ran) than on 7.1.2.81 and later, 8.0. `do-while` decisions are not affected (their line is the one of the first statement of the body) | compare line totals only between runs on the same kind of engine |
| `log-compile-failure` | Lucee 5.3, 5.4 and 6.0 (before 6.1; 6.1 and later load the same pages) | with the execution log on, a page with a loop or a `try` inside a `finally` fails to compile with a `NullPointerException` in the engine's own bytecode writer (ASM `MethodWriter.visitMaxs`): TestBox's `TestBox.cfc` is one (`testBundle()`; checked on 5.3.12.1, 5.4.8.2 and 6.0.4.10, and not on 6.1.2.47 to 8.0, where that page loads, although the same shape in another page fails the same way there). The page is `skipped` with its reason in `measure()` and `summary.txt`, not in `lines()`. **The agent avoids it** (it makes the statements write fresh jump labels each time, see [agent.md](agent.md#a-loop-or-a-try-in-a-finally-fresh-labels); `freshlabels=off` restores the failure), so **the word follows the agent**: it is left out while the agent's fresh-labels rewrite is in effect (the option is on and no Lucee class was refused, see `Coverage.freshLabelsActive()`), and said for the bundle, for an agent started with `freshlabels=off`, for an agent that refused one of the eight classes (not of the expected shape: one line on stderr) and for an agent that predates the flag. Lucee loads those classes at its first page compile, so before it the absence of the word is the agent's intention, not yet a fact: if a class is then refused the word appears in the next `capabilities()` (answers are not kept for this word), once, and stays | | with the bundle expect `skipped` files on those engines; the engine's own compiler is the cause, not the log |
| `static-blocks-unlogged` | an engine whose execution log does not record a `static { }` block: the bundle, an agent started with `pseudoconstructor=off` or one that left Lucee's `ExpressionUtil` unchanged, and any engine where the probe could not tell (the word is then said, as it always was). Not with the agent on 5.3 to 8.0 (checked: the block's statements are lines, once per class initialisation) | the statements of a `static { }` block have no line (Lucee compiles the block outside `initComponent`) | nothing: they are not executable lines. Where the word is absent they are lines, counting class initialisations, and a block that ran before `begin()` shows 0 (its lines stay, with 0 hits); after `recompile()` of the page the next class initialisation counts again, from 0 |

An example of `constant-output-merged` (the probe's own template, `cfml/ExecProbeTemplate.cfm`, is the same shape):

```cfm
<cfoutput>                 <!--- line 1: listed --->
#"a"#                      <!--- line 2: listed, one statement for lines 2 and 3 --->
#"b"#                      <!--- line 3: not listed --->
#variables.name#           <!--- line 4: listed --->
</cfoutput>
```

The words are a table of builds because they tell how a build compiles, which no probe of ours asks, except `static-blocks-unlogged`, `default-arguments-unlogged` and `constant-output-merged` (found by running) and `log-compile-failure` (the table says it for 5.3 to 6.0 and the agent leaves it out while its fresh-labels rewrite is in effect: nothing is run for it, the agent says it): they are found by running a small component (`ExecProbeSubject.cfc`) once per JVM in a request of its own that is in no capture, the first time `capabilities()` is called with a recorder (the first `capabilities()` of a JVM costs most of what the answer costs once: `test/execprobe/run.sh <image> agent caps` measured, in Docker on a loaded host, about 170 ms on Lucee 7.1 and 400 ms on 5.3 for the first call, 33 and 17 ms for the second on a loaded host (2 to 3 ms on a quiet one, since the answers are kept per instance); it is the probes together, these two are not measured alone; no recorder: not run), and the word is left out only when the probe saw the block's statement (the literal default's, for `default-arguments-unlogged`) logged ("unknown" keeps the word); each cutoff is the first build looked at on the other side (`EngineTraits`, in `cfml/` as the reference and in the Java analysis, kept equal by `test/branches/equivalence`). What is not a word, on purpose: the statements outside the functions of a component (`capabilities().pseudoConstructorLogged` says it, per agent), whether arm counts are exact (`exactCounts`), the pages compiled before the agent (`not-instrumented` in `getBranchesNotMeasured()`, per page), and the compile-time duplication of a `finally` body (every Lucee: reported per line as `jump-count-mismatch`).


A decision is `{kind, line, reached, arms: [{label, hits, measurable}], condition?: {from, to}, spans: [{from: {line, column, offset}, to: {line, column, offset}, hits, arm?}]}` (it also carries
`covered`, `total` and `arms[].exact`, which a consumer may ignore):

- `kind`: `if`, `switch`, `loop`, `catch`, `and`, `or`, `ternary`, `elvis`. One `&&` is two decisions (`left true`/`left false`, then `right true`/`right false`, each
  with its own `reached`); `a && b && c` is nested. `reached` is how often the decision was evaluated, `-1` when that cannot be known (a do-while loop: Lucee logs no
  offset for it; an `else if` whose parent is unknown). The `line` of a do-while is the line of the first statement of its body.
- The counts of `and`, `or`, `ternary` and `elvis` arms are exact once the code that ran them has finished (`exactCounts`), as the counts of statement decisions are: each thread counts in counters of
  its own (their memory: [docs/agent.md](agent.md#branches-inside-expressions)).
- **Spans** are the parts of the source a decision tells about: for `and`/`or` the operand tested (`hits` = `reached`); for a `ternary` the then result and the else result;
  for an `elvis` the left side (`hits` = `reached`) and the right side. Statement decisions have none. A span carries **`arm`** (additive, optional: absent means the part
  belongs to no arm) when it is the part that runs for one arm of its decision: the value is the `label` of that arm in the decision's own `arms`, and the span's `hits` is that arm's
  `hits`. The `ternary` has `then` on its then result and `else` on its else result; the `elvis` has `right` on its right side. The part that is tested has no `arm`: the operand of
  an `and` / `or` (it is evaluated whatever the outcome: its arms `left true` / `left false` are what the test gave) and the left side of an `elvis` (`hits` = `reached`, the arm `left`
  counts only the times it was there). So the labels `then`, `else` and `right` are the only values, a consumer looks the arm up by label, and a decision whose span could not be closed
  (see below), or a ternary on Lucee 7.0 (no spans), has no span to carry one. A statement decision (`if`, `switch`, `loop`, `catch`) has no spans, so no arm. Lines and columns are 1-based; a column counts **UTF-16 units** (an emoji is 2, a tab is 1),
  the end is exclusive, a line ends at a line feed, a carriage return or both (so a `//` comment ends there too), a CRLF file has the same columns as the LF one (the carriage return is the last character of its line, and no span ends after it), and a
  byte order mark is not counted (the parser does not). A span covers the whole part and is trimmed; the brackets that enclose a part are its own (`a || ( b )` has `( b )` as its right operand, a comment between the bracket and the part does not change that unless it holds a quote or a bracket); one that cannot be closed (unbalanced, ambiguous, the parser gave no position)
  is left out, never shortened, so a decision can have fewer spans than parts: a `null` literal, or `"#a#" & b`, has none. The spans of one decision never overlap. On Lucee 7.0 the AST gives a
  ternary the same node for its two results (LDEV-5977, `limits` has `ternary-spans`), so a ternary has no spans there (the other kinds do), and a statement
  whose ternary holds an `&&`, `||`, `?:` or another ternary is not measured (`jump-count-mismatch`).
- **`offset`** (additive, on every point of a span and of a `condition`; `capabilities().offsets`): the 0-based position of the point in **UTF-16 units from the start of the file, a byte order mark not counted**: the
  coordinates of `Coverage.fileHits( path ).offsets`. It is the same position as `line` and `column` (`offset = start of the line + column - 1`; a tab is 1, an astral character 2, a CR before an LF is the last
  character of its line), `to` is exclusive: `source.substring(from.offset, to.offset)` is the text of the span (BOM removed from the source first). The same on every engine that gives it.
- **`condition`** (additive, optional, `{from, to}` as a span's points): where the decision's tested expression is, for a consumer that matches a range of the source (a mutant) to a decision by containment. The range is
  trimmed and completed as a span is (brackets that belong to the expression and comments inside it are in; a comment at an end is out); one that cannot be closed means no key, never a guess. Per kind:
  `and` / `or`: the whole `a && b`, from the start of the left operand to the end of the right one, on both of the decisions of one `&&` (an operand's own enclosing brackets are in, brackets around the whole expression are not:
  they belong to whoever uses it as an operand); `ternary`: from the start of the test to the end of the else result; `elvis`: from the start of the left side to the end of the right one (none when one of these parts has no span, so none for a
  ternary on Lucee 7.0, `limits` has `ternary-spans`); `if` and `else if`: the expression between the brackets of the statement, **not** including the statement's own `(` and `)` (nor the blanks and comments just inside them), but
  including brackets that belong to the expression (`if ((a) && (b))` gives `(a) && (b)`, `if ((a && b))` gives `(a && b)`); `<cfif>` / `<cfelseif>`: the expression of the tag (`<cfelseif (b)>` gives `(b)`); a `for` loop: its test (`for (;;)`: none); `while` and
  `do { } while ( )`: the test, without the statement's brackets; `switch`: the discriminant, without the brackets; `<cfloop condition="...">` and `<cfswitch expression="...">`: the text between the quotes, as written (a `#` is
  in it: `expression="#a#"` gives `#a#`), blanks trimmed, none when the attribute is not quoted. No `condition` for `catch`, a `for ( x in y )` / `for ( x of y )` loop, a `<cfloop>` over a collection, a query, a list or from / to (nothing is tested), a
  `<cfloop condition>` or `<cfswitch>` whose attribute cannot be found, and, in general, where the range cannot be closed. A multi-line condition covers its lines (the comments between, with the line breaks); `line` stays the line of the statement.
- **Where the hits of a statement decision are**: a statement that begins with a keyword is logged just after the keyword (`if (`: on the blank before the condition; `for (`, `while (`, `switch (`, `return`, `break`): outside the range of
  `condition`. A consumer finds the decision from `condition` and reads the counts from the decision's own `arms` and `reached`; it does not look up an `offsetHits` key inside `condition`.

`getBranchesNotMeasured(path)` reasons, a fixed list:

| reason | when |
|---|---|
| `jump-count-mismatch` | the compiled code of the line has jumps the model does not know (a ternary or `&&` in a `finally`, a construct that was not checked): the line is withheld, no count can be wrong |
| `string-expression` | the `and`/`or` is in a string that Lucee evaluates at run time (`<cfloop condition="a and b">`): there is no jump |
| `expression-too-long` | with `=expressions`: an expression of the statement nests more than 200 logical operators (`and`, `or`, `xor`, `eqv`, `imp`, `?:`, ternaries), see [long condition chains](#long-condition-chains): the decisions inside the expressions of that statement are withheld. New word of the fixed list (additive, `apiVersion` stays 1) |
| `not-probed` | the agent could not add its probes to the compiled page, see [what the agent could not probe](#what-the-agent-could-not-probe): the decisions inside its expressions (`=expressions`), or the line of an argument default that is an expression, are not measured. New word of the fixed list (additive, `apiVersion` stays 1) |
| `analysis-failed` | the source could not be parsed or walked: every executable line (or every line with a jump) is listed |
| `not-instrumented` | the page has statements Lucee logs, but was compiled without the execution log (before the agent, or loaded from Lucee's class cache): `line` is 1 and stands for the file. A page with nothing executable (an interface, an empty component, a component whose functions are all empty, the empty component MockBox generates for a stub, and, with the bundle or `pseudoconstructor=off`, one with only pseudo-constructor assignments such as `this.name = "x";`) has no entry: `lines()` is `{}`, `branches()` is `[]`, it is 0 of 0. `PageHits.isInstrumented()` is false for both; the analysis parses the source, only for such a page, to tell them apart (a statement in the body of a function, closure or `cffunction`; in a template, any content but whitespace). The statements of a component outside its functions count when the agent logs them (`pseudoConstructorLogged`; the bundle and `pseudoconstructor=off` never do), except functions and `import`, which stay unlogged (a `static { }` block counts when it has a statement, as the agent logs it: a page compiled before the agent whose only logged statements are in a static block is `not-instrumented`; an empty block is not a statement) |
| `compile-error` | the page could not be loaded, or the path is not a source of the project: `line` is 1 and stands for the file |
| `stale-source` | the source on disk is not the one that was recorded (its CRC-32 differs from the recording's, checked at each call): the one entry of the file, `line` 1 standing for the file, like `not-instrumented` and `compile-error`. New word of the fixed list (additive, `apiVersion` stays 1): a consumer ignores a reason it does not know |
| `pseudo-constructor` | an `if` / `else if` / `switch` / loop / `try` with `catch` directly in the body of a component, outside its functions: Lucee never logs those statements, so the decision has no figure and is not in `branches()`; its line is not an executable line either. One entry per line (an `else if` has its own). A ternary, `&&` or `\|\|` there is measured from the jumps and is not listed. Added after the first five: a consumer that switches on the reason must accept it |

#### Long condition chains

The analysis walks an expression, and a chain that is long enough overflows the stack of the thread. An expression is measured up to **200 logical operators on one path through it** (`ChainLimit.MAX_CHAIN_OPERATORS`, the same in `cfml/ChainLimit.cfc`): a flat `a && b && ...` of 201 operands is, one of 202 is not. `and`, `or`, `xor`, `eqv`, `imp`, `?:` and ternaries count, whether the chain goes to the left or, with brackets, to the right; comparisons, `not`, casts, assignments and the other operators are passed through; a call starts again at 0.

Over the limit, the statement is listed as `expression-too-long` and has no decision inside its expressions. Its lines are measured like any other, an `if` or a loop keeps its own decision, and the other statements are not affected. Decisions written inside a function that is itself part of such an expression are not listed.

The limit is far above what is written by hand and below what gives way first, Lucee's own compiler, which overflowed (Lucee 7.1) at about 2000 operands on the default 1 MB stack, 840 on 512 KB and 300 on 256 KB; the analysis in Java at about 2600, 1150 and 500. A method can also be too large for the agent's counters, see below.

#### What the agent could not probe

The agent adds code to the compiled page. A method or class that would then be larger than the JVM allows (64 KB a method), or that cannot be rewritten for another reason, is left as Lucee compiled it: the page runs as without the agent, the console says so, and the file is listed as `not-probed`. Lucee compiles all the functions of a component into one method, so it is a property of the whole file, not of one function; splitting the file, or writing less in it, brings the figures back at the next compilation.

- **Jump counts** (`=expressions`): no decision inside an expression of the file has a figure. Every statement that has one is listed (`line` is its line; 1 for the file when its expressions could not be analysed). Lines, `fileHits` and the decisions of `if`, `switch`, loops and `try` are not affected.
- **Argument defaults** that are expressions (the lines only the agent logs): their lines are not executable lines of the file, so `lines()`, `fileHits` and the percentages do not have them. Each is listed; `fileHits` says it in `defaultsNotLogged`. The same happens for a page that was compiled without the agent being told (read from Lucee's class cache).

`measure()` entries and `offsets.json` carry `expressionsNotProbed` / `defaultsNotLogged`, the summary of a report has `notProbed` (the files) and `summary.txt` a `NOT PROBED` line. All of these are absent when nothing was missed.

**A file whose source is not the one that was recorded** (its CRC-32 on disk differs from the one of the recording; contract v2 4.7) is answered the same way by every call, for the global instance, for `forRequest( id )` and with the trailing request id: `lines( path )` **throws** `lucee.coverage.page` (the message says that the source is not the one that was recorded, with both CRC-32s); `branches( path )` and `partialLines( path )` are `[]`; `getBranchesNotMeasured( path )` is `[{line: 1, reason: "stale-source"}]`; `Coverage.fileHits( path )` does not throw and does not compare: it answers with the offsets of the page it reads and the `crc32` of the recording (see [fileHits](#reading-the-hits-of-a-file-without-a-page-class-filehits-and-recompile)), and the consumer compares that `crc32` with the one it expects. TestBox catches that error type from `lines()` (the file then has no lines). The offline export is not concerned: `reportFromOffsets` leaves out a file whose source differs and says so. Checked by `test/branches/stale.sh`.

**The CRC-32 of the recording** is read from disk when the capture records the first statement of the file (its own statements, also those of a closure run on behalf of another file, in the global figures or a request's), once per file and capture: `start()` begins again, and `recompile( path )` drops it. A file of which nothing was recorded has no such CRC-32: `crc32` is then the one on disk and every statement is 0. A file that could not be read at that first statement has `crc32` `""` and is stale; so is one with figures whose CRC-32 found no room (the capture keeps one for at most `maxEntries` files). A file left with nothing to execute (emptied, only comments) is stale like any other edit. What this does not catch:

- **an edit between the compilation of a page and its first statement in the capture**: a page Lucee does not compile again (an inspect setting of `never` or `once`, a page compiled before `start()` or before the edit was noticed) runs the old code while the CRC-32 is that of the new source. Call `recompile( path )` (or restart) after changing sources, then `start()`.
- an edit of a file made and undone before the report: the source is the recorded one again, the hits of the other version are those `staleHits()` leaves out or, at an offset both versions have, kept.

A request does not read the files again: it keeps the CRC-32 the capture had when the request first recorded the file, until `recompile( path )`, which drops the file's figures and CRC-32 in the reports and the running requests too (the request then reads 0 for it). So a file edited after the first statement of the capture and not recompiled with `recompile( path )` is stale for a later request too, even one that ran the new code only: `recompile( path )` or `start()` after changing sources. When the file of a statement cannot be told (a closure whose page class names no file that is found), the file of that class is stale.

`report()` and `measure()` list a stale file in `skipped` (with both CRC-32s) rather than give figures on lines of another source; it is then not in their `offsets.json` either. This includes a file the engine compiled again by itself during the capture: call `recompile( path )` after changing it and before running it again, or `start()`.


#### astQuirks: the position quirks of the engine's AST

`capabilities().astQuirks` (optional, additive, `apiVersion` stays 1) lists the quirks of the *positions* of Lucee's own AST that a static probe found **present** on the running engine: a sorted array of labels. It is for a consumer that maps AST nodes to source ranges. It explains an extent (a node that includes the blanks after it, a member expression that spans only its first part); it never makes a figure wrong, because the spans and the conditions are completed and trimmed from the text. A quirk that is absent or that the probe cannot tell is left out, so `[]` means "none found or none known", never "the AST is exact". The field is there whenever the probe could run (`branches` true: the tree of `astFromPath`, or of the engine's compiler on Lucee 5.3 to 7.0.1.50) and absent otherwise. A consumer ignores a label it does not know.

| label | the AST does this |
|---|---|
| `ast-extent-trailing-whitespace` | a node's end includes the blanks after it (`0 `, `n `; not a quoted string) |
| `ast-statement-starts-after-keyword` | an `if` / `for` / `while` / `switch` starts after its keyword; an `if` ends after the blank lines and comments that follow |
| `ast-child-before-parent` | a node starts after its own first child (`i++ < n` starts at `++`) |
| `ast-node-without-position` | some nodes have no start or end (`null`, a callee, a block, an `else if`, a `case`, an object property) |
| `ast-new-and-closure-span` | `new cfc.X(...)` spans only `new `; a closure starts after `function` |
| `ast-member-first-part-only` | a member expression (`a.b.c`, `foo.bar( 1 )`) spans only its first part (not on 8.0.0.310) |
| `ast-column-base-differs` | `column` is 0-based on line 1 and 1-based on the later lines |
| `ast-call-extent-before-semicolon` | a call ending in `)` takes the blanks that precede a `;` |
| `ast-do-while-without-start` | the `do ... while` statement has no start (not on 7.0.6.10, the pinned build; a start just after `do` was reported on 7.0.4.18 too, not probed here) |
| `ast-var-children-without-position` | the identifiers of a `var` declaration have no position |
| `ast-else-if-spans-chain` | the `else if` arm is a positioned `IfStatement` that starts at its `else` and ends where the whole chain ends (an arm with no position at all is `ast-node-without-position`, not this) |
| `ast-unary-plus-without-node` | a unary plus makes no node: in `x = +y` the operand is the only node of `+y` and starts after the `+` (a positioned `UnaryExpression` at the `+`, as on 7.1 and 8.0, is not this) |
| `ast-lowered-tag-shares-extent` | a script-form tag (`lock name="a" { ... }`) is lowered to synthetic nodes, nested ones of different types, that all read the whole tag (a tag node that covers it while its attributes and body statements are positioned inside it is not sharing) |
| `ast-parenthesis-not-in-extent` | the brackets of a parenthesised operand are not in the extent of the enclosing binary expression (`a - ( b * c )` ends before the `)`, `( b * c ) + 1` starts after the `(`) |
| `ast-index-literal-as-string` | the number inside the brackets of a member access (`x[ 1 ]`) is a positioned `StringLiteral` (`1 `), not a numeric literal: a consumer that matches `NumberLiteral` misses array indexes |

What the probe found (the committed facts, checked by `test/branches/statements.sh`, which writes them down per build): Lucee 7.1.2.195 the first ten words; 8.0.0.310 the same without `ast-member-first-part-only`; 7.0.6.10 the first ten without `ast-do-while-without-start`, with `ast-unary-plus-without-node`; 5.3.12.1, 5.4.8.2, 6.0.4.10, 6.1.2.47 and 6.2.9.4 (the compiler's tree) the first ten with `ast-unary-plus-without-node`, and without `ast-column-base-differs` and `ast-var-children-without-position`, which the probe cannot tell there (they are left out as unknown, not found absent). `ast-parenthesis-not-in-extent` is present on every one of them (5.3.12.1, 5.4.8.2, 6.0.4.10, 6.1.2.47, 6.2.9.4, 7.0.6.10, 7.1.2.195, 8.0.0.310); `ast-index-literal-as-string` is present on 7.1.2.195 and 8.0.0.310 only: on 7.0.6.10 the index is an `Identifier` with no position and on the compiler's tree (5.3 to 6.2) the index of `x[ 1 ]` has no node, so the probe cannot tell there (left out as unknown, not found absent); `ast-else-if-spans-chain` and `ast-lowered-tag-shares-extent` are present on none of them (the `else if` arm has no position; a script-form tag is one `CFMLTag` whose children are positioned inside it), and `ast-unary-plus-without-node` is absent on 7.1 and 8.0 (a positioned `UnaryExpression` at the `+`). Other builds are not probed: read the field, not a version. The probe parses a small source of ours (`cfml/AstQuirks.cfc` as the reference, `analysis/AstQuirks.java`; the table of labels is in each, kept equal by `test/branches/equivalence`) the first time `capabilities()` is called in a JVM and keeps the answer; the Java analysis (always the one used on 5.3 to 7.0.1.50, where only it reaches the compiler's tree) answers it, the CFML one only on an engine with `astFromPath`. It never throws: when it fails the field is left out.

### Partial lines

`lines()` adds up the statements that start on a line: `var f = function( x ) { return x + 1; };` reads 1 once the assignment ran, whether the function was called or not, because the
body is a statement of its own (an offset of its own, a count of its own) on the same line. `partialLines(path)` lists those lines:

```
[ { line: 12, reason: "statements-not-run", statements: 3, notRun: 1 } ]   // by line, [] when there is none
```

- A line is listed when **two or more statements start on it, some ran and some never did** (the offsets and hits Lucee logs, the ones that give `lines()`: each statement is counted on the line where it starts).
  `line` is a key of `lines()` whose hits are above 0; `statements` is how many statements start on it (2 or more) and `notRun` how many never ran (1 or more, fewer than `statements`).
- `reason` is a fixed list, `statements-not-run` today; a consumer that does not know a reason still has the line.
- What it covers: a one-line function, closure or lambda that was not called (`f = function() { ... };`, `( x ) => x + 1`, `arr.map( ( x ) => x * 2 )` over an empty array), `if ( a ) { ... } else { ... }` and `try { ... } catch { ... }` written on one line with an arm that did not run, a `for` or `while` body on its header's line that did not run, `case` bodies of a one-line `switch`, `return` after an `if ( x ) return` on one line, a statement after one that threw, `<cfif a>x<cfelse>y</cfif>` and `<cfloop><cfset ...></cfloop>` in a template. It is the same question for all: a statement that starts on the line never ran.
- What it does **not** say: which part of the line it is (no position, no span: the statements that ran are not told apart from the ones that did not), that a statement that ran ran to its end (a statement that threw counts as run), and nothing about the parts of an expression, which are the decisions of `branches()`. A line with a single statement is never listed (a function that was never called is a line with 0 hits). Statements that all ran, even a different number of times, or none, are not partial.
- Computed from the counts of each statement, with no parse of the source: the same on every engine (`partialLines` in `capabilities()` is `true` wherever the recorder is usable, `branches` false or not), the same answer from both analyses (`Coverage.cfc` calls `analysis/PartialLines.java` or `PartialLines.cfc`; `equivalence/run.sh` compares them). It is `[]`, never an error, for a file that cannot be analysed, for a page that was not instrumented, for a source that changed since the capture (the file is `stale-source` in `getBranchesNotMeasured()`), and for **a capture that dropped hits** (the [budget](#large-runs-the-budget-of-recorded-statements) was spent: a statement that ran could read 0, and the lines say nothing rather than a wrong thing).
- The line is the one `lines()` uses, so a statement of a pseudo-constructor counts as one line like any (its hits are instances created; a function line and such a line are not compared).

## Per-request coverage

By default one capture is global: `begin()` clears the counters, everything that runs is added to them, `report()` stops and reads. Two bundles run at the same time are mixed, and a
consumer that wants "what did *this* request run" cannot ask. Per-request coverage keeps the counters of each request apart (one thread writes them, so they are exact), adds them to the global
ones when the request ends, and gives each request a report with the same shapes as the global one. Nothing changes when it is not used (see [the cost](#what-it-costs)).

**Two ways in, which can be mixed**

```cfml
cov = new luceecoverage.Coverage( root = ..., mapping = ..., source = "src", level = "full" );
cov.begin();                          // once: the capture. It is never restarted between requests.

// 1. Explicit pair (for example a test runner, per spec or per bundle): the caller names the request.
cov.beginRequest( "bundle-17" );      // on the thread of the request: what this request runs from now on is counted for it
try { runTheBundle(); }
finally { report = cov.endRequest( "bundle-17" ); }   // a Coverage for that request alone (same as cov.forRequest( "bundle-17" ))
report.lines( path );  report.branches( path );  report.partialLines( path );  report.getBranchesNotMeasured( path );  report.measure();
cov.releaseRequest( "bundle-17" );    // frees the report

// 2. Automatic (for example mutation testing, a server measured by many parallel requests): every request is a request, with an id of its own.
cov.perRequestAuto( true );           // once
// ... inside any request, in a finally:
id = cov.currentRequest();            // "auto-12"; "" outside a request or when the mode is off
mine = cov.forRequest( id );          // readable from inside the request: what it has run so far; and by id after it ends, until released
```

- **The call shape.** `cov.forRequest( id )` returns a `Coverage` with the settings of `cov` whose `lines()`, `branches()`, `partialLines()`, `getBranchesNotMeasured()`, `measure()` and `report()` answer for that
  request. The four per-file calls also take the id as an optional last argument (`cov.lines( path, id )`): the same thing, and the existing calls without it are unchanged. Keys, shapes and file paths are the global ones, so
  per-request results can be merged with each other and with the global report.
- **A request that never runs a file does not list it**: `measure()` and `report()` of a request leave out the files it did not run (`lines( path )` of such a file, asked directly, answers with 0 hits for each
  executable line). An id that is unknown, released or expired answers as a request that ran nothing (an empty `measure()`, `lines()` at 0 with the keys of the file, `instrumented` as it is), never an error.
  `endRequest( id )` returns the report whatever the id; `Coverage.endRequest( id )` (Java) answers `false` for an id it does not know.
- **Tasks started by the request are credited to it.** A `cfthread`, a parallel `each`/`map`/loop, an `async` runs on a page context of its own, with the request's as its parent (`PageContext.getParentPageContext()`): its counters
  join the request that was running on the thread that started it, when it started it (a task started outside a request is not credited to a later one). `join` the tasks before the request ends when its report has to be complete there and then; a task that is not joined is a [thread that outlives its request](#threads-that-outlive-their-request).
- **A `cfinternalRequest` made inside an explicit request is part of it.** It runs on a page context of its own, on the same thread; with the automatic mode off its statements and jumps are counted
  for the explicit request. With the automatic mode on it is a request of its own, like every page context that no request started.
- **Abort and timeout.** The request's counters live in the execution log of its page context, which Lucee releases after an `abort`, a timeout or an error as it does after a normal end: that release ends the request
  (what it counted is kept, and added to the global counters). An explicit request that was never ended is ended the same way. Nothing leaks: the counters of a running request are the only thing held, and a request that is
  released by a thread other than its own (a timeout) is ended from that thread.
- **How long a report is kept.** A finished report stays until `releaseRequest( id )` (on a request that is still open: its id stays taken until it ends, and no report is then kept), or until it expires: at most `-Dlucee.coverage.maxRequests` finished reports (default 256, the oldest goes first), none older than
  `-Dlucee.coverage.requestTtl` seconds (600), and together no more recorded statements than the budget of a capture (`maxEntries`). Running requests are not dropped by that, and each one ends when Lucee releases its page context (also an explicit request that was never ended). As a safety net, at most `-Dlucee.coverage.maxLiveRequests` explicit requests (default 1024) are open at once: `beginRequest` over the limit first ends the oldest open one, whose report is kept like a finished one (it is not dropped). A new `start()` forgets every report (a request
  still running goes on, and ends into the capture it began in: it is not in the new one).
- **The budget.** A request records at most `-Dlucee.coverage.maxRequestEntries` distinct statements (default: the smaller of `maxEntries` and 100 000; a higher setting than `maxEntries` is brought down to it), counted for each of its page contexts while it runs (the request and every task it starts has that budget of its own), and once for the finished report: when the tasks together ran more, the report keeps the statements that come first by file path and offset, whatever the order in which the tasks ended, and counts the hits of the others as dropped for the request only (the global counters keep them); the hits of the ones that do not fit are counted as dropped, for the request (`droppedHits( id )`, and
  `partialLines()` of the request is `[]` as for a capture) and, when it ends, in the global `droppedHits()`. `report()` of a request gives its own `dropped`; its `stale` is that of the whole capture, and `fileHits()` is not answered for a request. The global budget applies to the global counters as before, when the requests are folded into them.

### Threads that outlive their request

A `cfthread` that is not joined, or one that stays in the background for good (a queue consumer, a scheduler), does not hold its request: the request ends with its own page context, and its report and the global counters have what the request ran.
The thread is then like a sub-request of its own, kept beside it until it ends:

- **It is still the request's.** What it runs, even a first statement after the request is over, is in the report of the request and in the global figures. When it ends it is added to both, once. A report that was read earlier can therefore still grow:
  `cov.requestThreadsRunning( id )` (`Coverage.requestThreadsRunning( id )`) is above 0 while it can.
- **It is read where it is.** Reads of a request and global reads (`lines()`, `measure()`, `branches()`, `droppedHits()`, `fileHits()`) add what the running threads have counted so far, without `stop()` and whatever `liveGlobalRead()` says; a thread that
  goes on while it is read can only be counted low. `cov.withThreads( false )` leaves them out (on by default); their counts are then added when they end, or at `stop()`, and `liveGlobalRead( true )`, which adds everything that runs, still adds them to global reads.
  An instance keeps the global figures of a capture it has read: ask a new `Coverage` for later ones.
- **`cov.threadsRunning()`** is how many there are. They are not in `requestsRunning()`. A thread that was started but has not run a statement yet is in neither count (what a thread is, is only known once it runs): a request that does not join its threads may still gain one after both read 0.
- **A new capture takes them over.** After `begin()`, a thread that was already running records into the new capture's global counters; it is no longer a thread of the old request. (A task of a request that is still running at `begin()` follows its request: it moves when the request ends.)
- **Releasing the report** (`releaseRequest( id )`, or its expiry) drops what the request holds; the thread goes on and is counted globally.
- **There is a cap.** At most `-Dlucee.coverage.maxDetachedThreads` threads (default 256) keep counters of their own: over it, the oldest are added to the global counters and their request's report, and what they run from then on is counted globally only.
- In the automatic mode a thread that no request started (it was started before the mode was on) is one of these from the start, under an id of its own.

### When the global report is complete

The global counters are the sum of the requests **that have ended**, plus, by default, what the [threads that outlived their request](#threads-that-outlive-their-request) have counted. While a request runs, its counts are in its own report, not in the global one:

- A **global read during a running request does not include it** (it is not lost: it is added when the request ends). `requestsRunning()` (`Coverage.requestsRunning()`) is the number of requests, and of tasks of running requests, that have not ended: when it and
  `threadsRunning()` are 0 the global counters and every report are final, save for a thread that has not started yet (see above). A consumer that reads the global report before gets a count that can only be low.
- **`stop()` does not wait.** It stops recording and adds the requests that are still running to the global counters at that moment (each once: their end adds nothing more); what a running thread records in the very instant of the call is the only
  thing it can miss. After `stop()` those requests keep their own report (what they counted before it). `requestsRunning()` and `threadsRunning()` after `stop()` say how many were still running, if the caller wants to know that the figures are complete.
- **Optionally, a global read can include the running requests**: `cov.liveGlobalRead( true )` (off by default) makes `lines()`, `measure()`, `jumps` and `droppedHits()` of the global report read the folded counters plus what the running requests
  have counted, under the lock a request's fold also takes (a request is added once, running or folded, never both; the fold of a request that ends while the read runs waits for the read, which is short). The sum can be **low** (a thread that
  goes on counting while it is read is read as of that moment), **never high**, never goes down from one read to the next, and equals the exact total once the requests have finished. It costs a pass over the running requests' counters on each global read,
  and nothing on the hit path. `hits > 0` is exact once the thread has run the statement. It does not make a count exact while a request runs.
- **Exactness.** A request's counts are written by one thread: they are exact once it has ended (and, for a running request, as of the moment they are read). The expression-arm counts of `=expressions` are per request too, so they are exact per
  request. The global ones are exact too (see `exactCounts`): outside a request each thread counts in counters of its own.

### What it costs

Off (no `perRequestAuto( true )`, no request open): a statement does what it did, plus one field read and one volatile read of a flag; a jump counts in its thread's counters. On: no atomic and no shared structure on the hit path (a plain-store counter of the request found through
two hash reads, as the global counter is today), one thread-local lookup per jump in `=expressions` mode, and, when a request ends, one pass over what it recorded (about 0.3 to 0.6 µs a recorded statement, so 6 to 12 ms for a request of
20 000 distinct statements). Memory is the request's recorded statements, about 200 bytes each, held until it ends (and for a report until it is released). Measurements: [docs/per-request-study.md](per-request-study.md).

### `capabilities()`

`perRequest` (the explicit pair is available), `perRequestAuto` (the automatic mode is available) are booleans, absent means false; both are true on the bundle and the agent of this version. They say the calls exist: the consumer switches the automatic
mode on with `perRequestAuto( true )`. (`apiVersion` stays 1: the fields are additive.) Whether the counters being read are final is not in `capabilities()` (it changes in time): ask `requestsRunning()` and `threadsRunning()`.

## Reading the hits of a file without a page class: `fileHits` and `recompile`

A tool that rewrites sources and measures what ran, many times a second (a mutation tester: instrument a file, run the tests, restore it), has no use for
`Coverage.cfc`'s folder walk. Two static calls on the recorder class do the two things it needs, from CFML
(`createObject("java", "io.github.xdecock.luceecoverage.Coverage")`) or from Java, in a request thread of Lucee 5.3 to 8.0, with the bundle or the agent.
`Coverage.cfc` has thin `fileHits(path)` and `recompile(path | array)` that call them (the instance does not use its `root` or `source` for them).
Whether this recorder has them is in `capabilities()` (`fileHits`, `recompile`, both additive, absent means `false`; `recorderProfile` is `"java"`, also
additive, absent means `java`; `apiVersion` stays 1).

| call | answer |
|---|---|
| `Coverage.fileHits(path)` | `{ offsets: { "<offset>": hits, ... }, lines: { "<line>": hits, ... }, crc32: "<8 lowercase hex>", instrumented: true \| false }`, a struct (ordered; with `offsets` ordered by offset). One key per counted statement, `0` when it did not run. The key is the 0-based position in **UTF-16 units from the start of the text, a byte order mark not counted**, the same offsets as `spans[].offset`; the hits of every page class of the file are added (one per mapping that reaches the folder, and the statements of an inherited component or a closure that sit on another class). `crc32` is the CRC-32 of the **raw bytes of the file, a BOM included** (`getCrc32()`), **as they were when the capture first recorded a statement of it** (those on disk now when it recorded none; `""` when they could not be read then): see [the stale-source rule](#asking-for-one-file). Compare it with the CRC-32 of the source you hold. `instrumented` is `isInstrumented()`'s: `false`, with `offsets: {}`, for a file with no statement the log reports (an interface, an empty component) or a page compiled before the log was on: not an error. Only when the agent could not probe argument defaults of the file, `defaultsNotLogged` (an array of lines): these figures lack them, see [what the agent could not probe](#what-the-agent-could-not-probe). `charset` (only for a file that is not read as UTF-8) and `charsetAssumed` (only when the engine could not say it): see [the charset of a source](#the-charset-of-a-source). |
| `Coverage.recompile(path)` | Makes the next request or compile of the file read it again, whatever the engine's freshness check says, and drops what the recorder holds for the previous compilation of the file. Returns how many page sources were flushed (one per mapping of the request that reaches the file). Also `recompile(array)` / `recompile(list)` (the total). |
| `Coverage.supportsFileHits()`, `Coverage.supportsRecompile()` | What `capabilities().fileHits` and `capabilities().recompile` say. `supportsRecompile()` needs a request (it asks the engine's page sources). |

**Where the page is looked up.** Inside the call, from the page context of the calling request: the page sources of the file in every mapping of the request (the
application's `this.mappings`, the server's mappings, component and custom tag mappings) whose folder contains `path`, as `Coverage.cfc` does. A page that is
loaded is asked again for its page (the engine recompiles it if its own check says it changed); when none is loaded, the first mapping loads (compiles) it, so a
file nobody ran is `instrumented: true` with every statement at 0. `path` is the canonical absolute path, the keys of `lines()` and `branches()`.

**Errors.** `fileHits` throws type `lucee.coverage.page` (a Java caller gets `PageFiles.PageError`) with the path in the message when the path is not a file, is under
no mapping of the request, or does not compile (the message ends with the engine's reason), and when it is not called from a Lucee request (a plain Java thread).
`recompile` throws the same type for a path under no mapping or outside a request; it never throws for a file that was not loaded or no longer exists.

**Which paths are accepted.** `path` is resolved under the mappings of the request, and is bounded: once symlinks and `..` are resolved (the canonical path), it must be a regular file (not a directory) that lies under the physical
folder of a mapping of the request (so a symlink inside a mapping that leads out of it is refused), and its extension must be one the engine runs as CFML (`lucee.runtime.config.Constants.getExtensions()`; `cfm`, `cfml`,
`cfc` and `cfs` when the engine does not say). Any other path raises `lucee.coverage.page` with a message that names the rule ("not a regular file", "not a CFML file", "not under a mapping"), and nothing of the file's
content, CRC-32 or offsets. Within these rules any readable CFML file under a mapping is read, so pass paths your own tooling chose, not request input; `recompile` of a file that no longer exists is still accepted.

**While a capture runs, and after `stop()`.** `fileHits` reads what `start()` has recorded so far: during a capture it is live (call it again, the numbers have moved),
after `stop()` it is frozen until the next `start()`, which clears it (statements back to 0). It does not depend on the capture state otherwise, and before any
`start()` every statement is 0. Nothing is cached: each call reads the file's bytes and the recorder again (only the CRC-32 is the one kept with the capture). It is safe to call from several threads.

**`recompile`: what it does and on which engines.** `pagePoolClear()` is not enough for this: it drops the pages from the pool, but the engine then loads the
compiled class it kept in its classes folder when the source's modification date is the one it recorded, so a file rewritten within the date's resolution (or with the date
put back) keeps its old page, and with an `inspectTemplate` of `never` or `once` a rewritten file is never looked at. `recompile` calls the page source's own
`flush()` for each mapping that reaches the file, which drops the page and deletes its class file, and then removes from the recorder the hits keyed by the file's path and by its
earlier page classes, and every remembered counter (so no new hit goes to a counter that was dropped). Verified (`test/filehits/run.sh`, a mapping with
`inspect: "never"` and the modification date put back after each of six rewrites in about a second, the next request runs the new source, `fileHits` shows its
statements and CRC and none of the earlier hits): **Lucee 5.3.12.1, 5.4.8.2, 6.0.4.10, 6.1.2.47, 6.2.9.4, 7.0.6.10, 7.1.2.195 and 8.0.0.310** with the agent, and **5.3, 5.4**, 6.2, 7.1 and 8.0 with the bundle (the bundle works on Lucee 5: its log is the `<execution-log>` element of `lucee-server.xml`, see [step 2](#2-install-the-bundle-in-the-server)). A page with a `static { }` block is recompiled too (agent): the lines count once per class initialisation, and the hits of the old class are dropped (5.3 to 8.0).
The probe that chose `flush()` (a rewrite with the same size and the same date, `inspect` `never` and `once`, on every engine above) found that `pagePoolClear()`,
`PageSource.clear()` and `Mapping.flush()` all leave the old page, while `PageSource.flush()` and `Mapping.clear(path)` read the file again; `capabilities().recompile` is `true`
where the page sources have a `flush()` and `false` where they do not (none of those engines).
Limits: the mappings it flushes are those the calling request sees (a page loaded through a mapping of another application is not touched, and its hits stay); a
request still running on the old page while `recompile` is called may lose or add a few hits; the page sources of other requests' components that were already
instantiated keep running the old code (an object made before the call is the old class).

## Large runs: the budget of recorded statements

The recorder keeps one counter per distinct statement that ran. That is bounded by the size of your code, unless something executes an endless
number of distinct statements: a mutation-testing run that writes a variant of a file per mutant, or a server that generates code. So a capture holds
at most a **budget** of counters: by default heap/1000 statements (about a quarter of the heap at the roughly 250 bytes a statement costs), between 250 000 and 10 million. A budget you set is held to a ceiling of the same quarter of the heap, and a larger value is the ceiling, with a line on stderr.

Past the budget, the statements already recorded keep counting, a statement seen for the first time is not recorded (its hits are counted as
*dropped*), and the run says so: once on stderr, and as a line in `summary.txt`:

```
WARNING 1234 hits were not recorded: the budget of 536870 statements was spent (raise it with -Dlucee.coverage.maxEntries)
```

A capture that dropped hits is short: treat that line as a failure of the measurement, not as a coverage figure.

| | |
|---|---|
| `-Dlucee.coverage.maxEntries=<n>` | Sets the budget for the JVM. The `LUCEE_COVERAGE_MAX_ENTRIES` environment variable does the same; the property wins. `0` or absent: automatic. Something that is not a whole number of 0 or more is ignored with a line on stderr (more than an int holds is the largest int). |
| `Coverage.setMaxEntries(n)` | Sets it at runtime (`0` returns to the automatic budget). It can change while recording: a lower budget stops new counters and removes none. |
| `Coverage.maxEntries()` | The budget in force. |
| `Coverage.maxEntriesCeiling()` | The most a budget can be in this JVM (a quarter of the heap at about 250 bytes a statement, never fewer than 250 000): `setMaxEntries`, the property and the environment variable are clamped to it. |
| `Coverage.entries()` | How many counters the capture in progress holds. |
| `Coverage.budgetSpent()` | The budget that was spent in the capture in progress (it may have been raised since), or 0 if none was: the number `summary.txt` names. |
| `Coverage.staleHits()` | Hits recorded and left out of the figures because the loaded page lists no statement at their offset: a file edited and compiled again during the capture, or a statement shape the offset scanner does not know. Normally 0; above 0, `summary.txt` says so (`WARNING n recorded hits are not in the figures`). |
| `Coverage.droppedHits()` | How many hits of the capture in progress were lost to the budget. Above 0, the figures are short. |
| `Coverage.start()` | Begins a new capture with a **full budget** and no dropped hits: start one per mutant, or per group of tests, and read `droppedHits()` after each. |

From CFML: `createObject("java", "io.github.xdecock.luceecoverage.Coverage").setMaxEntries(2000000)`. `report()` and `write()` return a `dropped` figure
in the summary struct (and `stale`, see `staleHits()`); `summary.txt` carries each warning line only when its figure is above 0. Nothing else about the reports changes.

Over budget the run is not slower than under it (for the statements Lucee gives an id, see [how it works](how-it-works.md#limits)): a statement with no room is remembered as such, in a bounded cache that forgets the least recently hit
first (see [how it works](how-it-works.md#limits)).

## What a line report contains: tags, islands, script

Lucee reports statements, at the offset where they start, and the line report puts each on the line of that offset. A line ends at a line feed, a carriage return or both. A source is read as its byte order mark says (UTF-8, UTF-16), else with the charset the engine reads it with: the server's template charset, or the `pageencoding` of the file, which wins (see [the charset of a source](#the-charset-of-a-source)). `test/recorder` checks what follows on Lucee 6.1,
6.2 and 7.1 (78 tag and script snippets, three components, tag islands, and tag, script, island, script, island, script nested). The three agree, but for the points marked.

**The text between two tags is a statement for Lucee, and the report treats it as text, not as code.** A newline or a space between `</cfif>` and the next tag is output, and Lucee logs
it at its first character, right after the `>` of the tag before it. So:

- Whitespace-only text is left out: a `<cfset a = 1>` followed by a newline reports 1 hit for one run, and a closing `</cfif>`, `</cfloop>` or `</cfscript>` is **not** a line of the report
  (nothing on it runs). A line is reported when Lucee logs a statement on it, and it logs none for `<cfelseif>` (whatever its condition), `<cfelse>`, `<cfcase>`,
  `<cfdefaultcase>`, `<cfcatch>` and `<cffinally>`.
- A blank constant written through `#...#` (`#" "#`, `#""#`) is a statement of the page, not layout: skipped, it is an uncovered line. When Lucee makes one text of it and of the
  whitespace around it (`constant-output-merged`: in a `<cfoutput>` block, on lines of their own), that text is blank and is left out.
- Text with something to read (a line of HTML) is counted on the line of its first visible character (a `<!--- --->` comment before it is not part of it), so **a block of HTML skipped by a `<cfif>` is an uncovered
  line**. The expression text of `<cfoutput>#x#</cfoutput>` is a statement of its own and is reported where it is.
  A run of text is one statement: it is on the line of its first visible character only.
- **With the bundle, some HTML is never logged**, because Lucee gives no position to a text that starts with a `</` right against a tag (`<cfelse></td>`,
  `<cfcase value="1"></li>`, `<cfcatch></p>`), against an `#expr#` (`#x#</b>`) or at the start of a file or of a body. That text, with what follows it up
  to the next tag or `#expr#`, is in no figure: a skipped branch can leave nothing uncovered, and an included file that starts with `</div>` and holds
  only HTML has no executable line, so it reads 100% whether it ran or not. **The agent gives these texts a position** and they are reported like any other
  (see [agent.md](agent.md#a-text-that-starts-with-); `closingtext=off` restores the behaviour above).
- In `offsets.json`, whitespace-only text is not a statement, and a text statement is at the offset of its first visible character; a branch arm that holds only HTML starts there.
- Lucee's *externalize strings* setting (`externalizeStringGte`, off by default) changes nothing here: the texts it moves out of the compiled page are read from the `.txt` file
  Lucee writes beside the class. A page whose file cannot be read is not measured (`skipped`).

**Script.** A statement is on the line where it starts: a statement over several lines, or a string over several lines, is one line. Not reported: the lines of `else if`,
`else`, `case`, `default`, `catch` and `finally`, a closing brace, a continuation line, and `do {` from Lucee 7.1.2.81 (earlier builds report it: the quirk `do-statement-logged`). A script `<cfscript>` block, a `lock`,
`savecontent`, `transaction`, `thread`, `silent` or `loop` statement and a closure or a lambda are reported like any other statement.

**A component's own statements** (outside its functions: `pc = 1;` in a script component, a `<cfset>` or a `<cfproperty>` straight inside
`<cfcomponent>`) are reported by the agent, not by the bundle or with `pseudoconstructor=off` (`capabilities().pseudoConstructorLogged` says which, see [agent.md](agent.md#the-statements-outside-the-functions-of-a-component)). Code after a `<cfcontinue>` in a loop is not reported (the compiler drops it).

**Tag islands** (a fenced tag island in a script component) and script inside tags, at any depth, follow the same rules. A fence on a line of its own is not a reported line,
opening or closing; on Lucee 7.1 the line of HTML that follows an opening fence shows 2 hits for one run. On Lucee 6.x and 7.0, two islands with no statement between them (comments are not one) are one
statement of text, on the line of its first HTML like any run of text: HTML in the second one is on its own line only when the first has none.

**Not checked.** The tags that need an extension or a service the stock image has not (`cfchart`, `cfform`, `cfftp`, `cfcachecontent` are not defined in it; `cfstoredproc`, `cfpdf` need
a datasource or a file), and the tags that end or rewrite the response (`cfabort`, `cflocation`, `cfcontent`, `cfhtmlhead`). Branch coverage was not checked on islands.

### The charset of a source

Lucee's offsets count characters, so a file must be decoded here as Lucee decoded it. A byte order mark says it. Without one, and when the file has a byte above 127 (ASCII reads the same everywhere) or a NUL (UTF-16 under the template charset), the engine's compiler parses the file and says which charset it used; neither the setting nor `pageencoding` is read by this tool. The answer is kept per file content until `recompile`. A charset that is not UTF-8 is written in `offsets.json` (`charset` per file, and `templateCharset` for the server's default, which `bin/offsets-to-report.sh` passes to its throwaway Lucee) and returned by `fileHits` (`charset`).

When the engine cannot be asked, the server's template charset (else UTF-8) is assumed, and this is said: a line on the stderr of the JVM, a `WARNING <file>:` line in `summary.txt`, `charsetAssumed` in `offsets.json` and in `fileHits`. The lines of such a file may be off where it has non-ASCII text. An argument default of such a file is not probed by the agent: it is listed as [not probed](#what-the-agent-could-not-probe). Checked by `test/charset/run.sh`.

`reportFromOffsets` can be run on any server, also one with another template charset than the recording's. The export records the charset of each file that is not read as UTF-8, and the line and branch figures use it. A file that the reporting engine would read otherwise (an export recorded on a windows-1252 server, reported on a UTF-8 one), or whose reading it cannot tell, is analysed from a temporary copy: the source decoded with the recorded charset, written as UTF-8 with a byte order mark (which wins over the template charset and `pageencoding`), under the engine's temporary folder with the same extension. Offsets count characters, so they and the lines and columns of the branches are those of the recording. The copy is deleted after the analysis and the report names the original file. A file that cannot be analysed this way (the copy does not parse) keeps its lines and is listed as `BRANCHES NOT ANALYSED` with the reason.

## Safety

- **Test runs, not production.** Every statement of an instrumented page calls the recorder, and an instrumented page is compiled with the log
  calls: with the bundle that is every page, with the agent every page the `include`/`exclude` options leave in (see [the agent](agent.md#only-instrument-your-own-code)).
  Nothing listens on a port or sends anything, but the cost is real.
- **`outputDir`, `root`, `source`, `include` and `exclude` are for your test harness.** `report()` creates and overwrites files in
  `outputDir`: never pass it, or `root`, a value that comes from a request (the fixtures under `test/` read `url.outputDir` because they
  run on a throwaway CI server, do not copy that).

## Troubleshooting

| Symptom | Cause |
|---|---|
| `java.lang.ClassFormatError: Truncated class file` from `DynamicInvoker` (Lucee 6.1, concurrent requests) | A race in Lucee 6.1, with or without this tool: a request reads the class Lucee generates for a Java call while another is still writing it. It happens on first calls; run the request again, or use Lucee 6.2+, which locks the file |
| `The function [putIfAbsent] does not exist in the Struct` (or another method that the Java object has: `get`, `entrySet`, `incrementAndGet` on a number, ...), Lucee 6.1, concurrent requests | The same race, on a Java object that CFML also sees as a struct, a number or another of its types: Lucee drops the `ClassFormatError` there and reports the method as missing. `forRequest()` and `releaseRequest()` take turns under a lock (`luceecoverage.scopes`) for this reason; the other calls (`measure()`, `lines()`, `beginRequest()`, your own code) are not protected: run the request again, call them once from one request before the concurrent ones, or use Lucee 6.2+ |
| `0%`, or no `coverage/` folder | The bundle is not loaded: look for the `loaded ExecutionLog class` log line; the server must be started *after* `install-bundle.sh` (on Lucee 5, check that `lucee-server.xml` has the `<execution-log>` element: Lucee 5 does not read `.CFConfig.json`) |
| `no class with name [io.github.xdecock.luceecoverage.LineRecorder] found` | The jar was not in `lucee-server/bundles` (a jar in `deploy/` or `lib/` is not a bundle), or its classes are missing |
| A template is listed `SKIPPED ... Method too large` | The 64 KB method limit with the log on: split the template into includes (and repeat `<cfimport>` in each) |
| `Total coverage` is lower than expected | Pages compiled before the log was on measure as empty: start from a fresh class cache |
| `java.lang.NullPointerException` from `testbox/system/TestBox.cfc` (Lucee 5, 6.0) | The engine cannot compile TestBox with the log on: use the endpoint of step 4 |
| Executable lines are shifted, or an unrun branch is missing, in script components (`.cfc`) | An engine whose offsets need a correction `Coverage.cfc` does not know: see [how it works](how-it-works.md#engine-differences) |
| `HTTP 000` on the report request | The server is not running any more: request the report earlier (step 4) |
| `No matching function [HTML]` or similar from `Coverage.cfc` | An old release: update, `write()` now takes `withHtml` and `unanalysed` |
| `lucee.coverage.engine` from `begin()` | The recorder cannot run on this engine: an agent jar older than the boot delegation change on Lucee 7.0.0.294 to 7.0.2.97 (the pages cannot load the recorder's classes: `capabilities().recorder` is `blocked`). Use the current agent jar, the bundle's execution log (Lucee 7.0.1.100+), or Lucee 7.0.2.98+ |
| `lucee.coverage.branches` from `init()` or `report()` | Branch coverage parses the sources with Lucee 7.0.1.100+ (`astFromPath`, whose tree has no usable positions in 7.0.0.296 to 7.0.1.50), or with the Java analysis of the bundle or agent on Lucee 5.3 to 7.0.1.50 (the engine's compiler): this is an old bundle or agent, or `analysis = "cfml"` on an engine without `astFromPath`; update the jar, or use `level = "line"`, or analyse the `offsets.json` export on a 7.x |
| `lucee.coverage.level` from `init()` | `level` must be `line` or `full` |
