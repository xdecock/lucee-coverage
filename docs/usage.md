# Using it in CI

The recipes below are written for GitLab CI and carry over to any CI that can start a CommandBox server.

## 1. Get the release

Download `lucee-coverage-<version>.zip` from the GitHub Releases page and unzip it:

```sh
curl --fail --location -o lucee-coverage.zip \
  "https://github.com/xdecock/lucee-coverage/releases/download/v<version>/lucee-coverage-<version>.zip"
unzip -q lucee-coverage.zip -d lucee-coverage
```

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

Check the server log for `loaded ExecutionLog class io.github.xdecock.luceecoverage.LineRecorder`. If it is absent, the bundle
is not loaded and every report will be empty.

## 3. Unit tests with TestBox

Lucee 6.1 and later only: on Lucee 5 and 6.0 the engine cannot compile TestBox with the execution log on, so measure the
run with the endpoint of step 4 instead (it needs no TestBox).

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

- Each file has a `crc32` of the source it was recorded from (a quick checksum, only there to tell that a file changed). The reports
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

Coverage has two levels, chosen when you create `Coverage`: `level = "line"` (the default) and `level = "full"`, which adds the
branch figures. Recording is the same at both, so the level only decides what `report()` does at the end:

```cfml
coverage = new luceecoverage.Coverage(root = root, mapping = "/root", source = "src", level = "full");
```

`full` parses every source (about 40 ms per file on Lucee 7.1, several times the cost of the line report). `begin()` starts a
thread that loads the pages and parses them while the tests run, and `report()` (or `analyzeBranches()`) waits for it and only counts the
arms of each decision, which is quick: on TestBox's `system/` folder (90 files) the analysis after a 10 second run took 27 to 65 ms instead of
3.8 s. A file the thread did not reach, or whose statements changed, is parsed at report time. Without time between `begin()` and
`report()` there is nothing to hide the parse behind, and it costs what it did. Keep `line` where the report time matters. `init()` throws `lucee.coverage.branches` on an engine older than 7.0.0.296
rather than letting the run record and fail afterwards. `report(outputDir, withOffsets, withBranches)` follows the level unless the call
passes `withBranches` itself.

`report(outputDir, withOffsets = false, withBranches = true)` adds branch figures: for every decision (`if`/`else if`/`else`,
`switch`, loops, `catch`, script and tag forms) how many of its arms ran. It parses the sources, so it needs **Lucee
7.0.0.296 or later** (`astFromPath()`); on an older engine it throws before the recording is stopped, so nothing is lost.
`offsets.json` is the data to analyse elsewhere (`Decisions.cfc` and `Branches.cfc` on a Lucee 7.1+; there is no ready-made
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

Lucee reports statements, at the offset where they start, and the line report puts each on the line of that offset. `test/recorder` checks what follows on Lucee 6.1,
6.2 and 7.1 (76 tag and script snippets, three components, tag islands, and tag, script, island, script, island, script nested). The three agree, but for the points marked.

**The text between two tags is a statement for Lucee, and the report treats it as text, not as code.** A newline or a space between `</cfif>` and the next tag is output, and Lucee logs
it at its first character, right after the `>` of the tag before it. So:

- Whitespace-only text is left out: a `<cfset a = 1>` followed by a newline reports 1 hit for one run, and a closing `</cfif>`, `</cfloop>` or `</cfscript>` is **not** a line of the report
  (nothing on it runs). The same goes for `<cfelse>`, `<cfcase>` and the like: a line is reported when something on it is code.
- Text with something to read (a line of HTML) is counted on the line of its first visible character, so **a block of HTML skipped by a `<cfif>` is an uncovered
  line**. The expression text of `<cfoutput>#x#</cfoutput>` is a statement of its own and is reported where it is.
- In `offsets.json`, whitespace-only text is not a statement, and a text statement is at the offset of its first visible character.

**Script.** A statement is on the line where it starts: a statement over several lines, or a string over several lines, is one line. Not reported: the lines of `else if`,
`else`, `case`, `default`, `catch` and `finally`, a closing brace, a continuation line, and `do {` on Lucee 7 (6.1 and 6.2 report it). A script `<cfscript>` block, a `lock`,
`savecontent`, `transaction`, `thread`, `silent` or `loop` statement and a closure or a lambda are reported like any other statement.

**A component's own statements are not measured.** What sits in a component outside its functions (`pc = 1;` in a script component, a `<cfset>` or a `<cfproperty>` straight inside
`<cfcomponent>`) is not reported, neither as executable nor as covered, on every engine tested. Code after a `<cfcontinue>` in a loop is not reported either (the compiler drops it).

**Tag islands** (a fenced tag island in a script component) and script inside tags, at any depth, follow the same rules: the opening fence is a reported line (2 hits on Lucee 7.1,
1 on 6.1 and 6.2), the closing fence is not.

**Not checked.** The tags that need an extension or a service the stock image has not (`cfchart`, `cfform`, `cfftp`, `cfcachecontent` are not defined in it; `cfstoredproc`, `cfpdf` need
a datasource or a file), and the tags that end or rewrite the response (`cfabort`, `cflocation`, `cfcontent`, `cfhtmlhead`). Branch coverage was not checked on islands.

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
| `0%`, or no `coverage/` folder | The bundle is not loaded: look for the `loaded ExecutionLog class` log line; the server must be started *after* `install-bundle.sh` |
| `no class with name [io.github.xdecock.luceecoverage.LineRecorder] found` | The jar was not in `lucee-server/bundles` (a jar in `deploy/` or `lib/` is not a bundle), or its classes are missing |
| A template is listed `SKIPPED ... Method too large` | The 64 KB method limit with the log on: split the template into includes (and repeat `<cfimport>` in each) |
| `Total coverage` is lower than expected | Pages compiled before the log was on measure as empty: start from a fresh class cache |
| `java.lang.NullPointerException` from `testbox/system/TestBox.cfc` (Lucee 5, 6.0) | The engine cannot compile TestBox with the log on: use the endpoint of step 4 |
| Executable lines are shifted, or an unrun branch is missing, in script components (`.cfc`) | An engine whose offsets need a correction `Coverage.cfc` does not know: see [how it works](how-it-works.md#engine-differences) |
| `HTTP 000` on the report request | The server is not running any more: request the report earlier (step 4) |
| `No matching function [HTML]` or similar from `Coverage.cfc` | An old release: update, `write()` now takes `withHtml` and `unanalysed` |
| `lucee.coverage.branches` from `init()` or `report()` | Branch coverage parses the sources with Lucee 7.0.0.296+ (`astFromPath`); use `level = "line"` on an older engine, or analyse the `offsets.json` export on a 7.x |
| `lucee.coverage.level` from `init()` | `level` must be `line` or `full` |
