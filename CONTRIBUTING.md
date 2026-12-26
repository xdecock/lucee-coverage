# Contributing

## Build

```sh
docker run --rm --user $(id -u):$(id -g) -e GRADLE_USER_HOME=/tmp/gradle -v "$PWD":/w -w /w \
  gradle:8.14.9-jdk17@sha256:0da1c6e88b4ecd8bb23aeb8969dff86067e20370e7a8c6cf8dcd1d005d077401 gradle --no-daemon dist -Pversion=0.0.0-local
```

gives `build/distributions/lucee-coverage-0.0.0-local.zip` (and the bundle and the agent in `build/libs/`). The jars target Java 11 (the build image runs JDK 17); no dependency to
install: ASM is downloaded and embedded, Lucee is `compileOnly`.

The CommandBox module zip (`commandbox/` + the agent + `cfml/`) is `gradle commandboxModule`, tested by `test/commandbox/run.sh <zip>`: see [docs/commandbox.md](docs/commandbox.md).

## Pinned test images and downloads

The Lucee images the tests run are pinned by digest in `test/lib/images.sh` (scripts accept `7.1` or `lucee/lucee:7.1` and map it through the pin; any other reference passes through unchanged).
`test/lib/images/Dockerfile` repeats the pins so that Dependabot proposes the bumps; copy the new digest into `images.sh` too (`test/lib/check-images.sh`, run by CI, fails when they differ).
The Lucee jars of `test/branches/engines-70x.sh` are pinned by SHA-256 in that script, and the TestBox that `test/integration.sh` installs by the SHA-256 of its installed file tree.

## Unit tests

`gradle test` runs the JUnit tests (`src/test`) and writes a JaCoCo report to `build/reports/jacoco/test/html`; CI runs `gradle test dist` and
uploads that report as the `unit-test-coverage` artifact. The pages are generated with ASM, and Lucee's classes are stood in for by minimal copies
under `src/test/java/lucee`. `LineRecorder` (it implements Lucee's real `ExecutionLog`) and `Agent` (`premain` needs a live JVM) are covered by the
integration tests below instead.

`gradle luceeApiCheck` (CI runs it; it needs JDK 21 or later, for Lucee 8's class files) compiles the sources against every supported Lucee: the one
jar that is shipped must link on all of them, and its classes must come out byte for byte the same. The versions are in `build.gradle`; it covers
Lucee's public API only (`src/luceeApi/java` states what the agent reaches by reflection), the engine's core is covered by the tests on real engines.

The agent's execution log is a class generated at run time (`GeneratedLog`), with a `java.lang.reflect.Proxy` as the fallback (see [docs/agent.md](docs/agent.md#how-a-statement-event-is-recorded)); both end in `StatementLog.hit`, which also holds the per-log cache, so a change to how a statement is recorded
goes there and nowhere else (`LineRecorder`, the bundle's log, extends it). `HookLogTest` and `HookRequestsTest` run twice, over the generated class and over the Proxy (`HookLogProxyTest`, `HookRequestsProxyTest`). To compare the two, or to run an integration suite over the Proxy,
start the agent with `-Dlucee.coverage.generatedLog=false` (or `LUCEE_COVERAGE_GENERATED_LOG=false`): that is the only reason for the property. `StatementLogTest` has one test for each reason the cache is dropped and the stress test (hits racing resets, forgets and requests); a new reason
to drop it (a new way a counter can become stale) needs its test there.

## Test

`test/integration.sh <unzipped release>` needs `box`, `jq` and `curl`, and downloads Lucee and TestBox. It is the same
thing CI runs, on the zip the build job made:

```sh
unzip -q build/distributions/lucee-coverage-0.0.0-local.zip -d /tmp/release
test/docker.sh /tmp/release                 # the OSGi bundle
MODE=agent test/docker.sh /tmp/release      # the Java agent
MODE=agent-include test/docker.sh /tmp/release   # the agent told which folders to instrument
```

`MODE=bundle` (default) installs the OSGi bundle in the server; `MODE=agent` starts it with `-javaagent` and installs nothing; `MODE=agent-include`
is the agent with `include=` on the fixture folder (see [docs/agent.md](docs/agent.md)).
It runs a fixture app (`test/fixtures`) twice: through `Coverage.cfc` alone, and through TestBox with the generator.
`LUCEE_ENGINE` (default `lucee@6.2.3`) and `TESTBOX_VERSION` (default `7.2.2`) select the versions; `SKIP_TESTBOX=1` runs
only the first scenario (for engines that cannot compile TestBox with the log on). CI runs it once per engine and mode, see the
`integration` matrix in `.github/workflows/ci.yml`. The checks are in
`test/check.sh` and `test/check-testbox.sh`, bash and awk only (the CommandBox image has little else).

`test/externalize/run.sh [image]` checks that with Lucee's externalize-strings setting on (`GTE=<n>`, default 10; `-1` off) the line report is the one of the setting off (docker, `jq` and the jar from `gradle dist`; the bundle, Lucee 5.3 or later). CI runs it on 5.3, 6.2, 7.1 and 8.0; `test/shared/run.sh` does not.

The recorder under load (closures, a file compiled again, a budget of recorded statements) has its own check: `test/recorder/run.sh [image]` (docker, `jq` and the jar from `gradle dist`, Lucee 5.3 or later; `test/lib/config.sh`, which the suites that run the bundle share, prepares the log the way the image reads it: the repo config merged over the image's own `.CFConfig.json` on Lucee 6 and later, so the extensions that define cfdocument, cfmail and cfzip stay, and an `<execution-log>` element inserted in a copy of `lucee-server.xml` on Lucee 5, which ignores `.CFConfig.json`).

The decision finder and branch figures have their own check: `test/branches/run.sh` (docker and the jar from `gradle dist`; `UPDATE=1` rewrites the expected files,
read the diff) on Lucee 7.1 (and 7.0 and 8.0: `test/branches/run.sh lucee/lucee:7.0`, `lucee/lucee:8.0`; `test/branches/expressions.sh` runs the fixtures of the expressions on 5.3 to 8.0 with a listing for each kind of engine, see its header), and `test/branches/engines.sh` (docker and `jq`) records the fixtures on every engine and joins them with a 7.1 parse.
`test/branches/engines-70x.sh` runs the agent on the Lucee 7.0.x builds that used to break it (7.0.0.294, 296, 395, 7.0.1.50, 7.0.1.100, 7.0.2.97, 98, and 7.0.2.106 with `-Dlucee.dynamic.invocation=true`) and checks that the agent loads, `capabilities()` (recorder `ok`, `parser` `compiler` up to 7.0.1.50 and `astFromPath` from 7.0.1.100, `limits`, `branches` and `expressionsReason` by build), the lines of a recorded page and the decisions of `branches()`, and runs `test/per-request/run.sh` on the image of each build (`SKIP_PER_REQUEST=1` leaves it out). It fetches the jars from `https://cdn.lucee.org` into `$LUCEE_JARS_DIR` (default `~/.cache/lucee-coverage/jars/<version>/lucee.jar`; put a jar there to run offline), skips a build it cannot get with a message (`REQUIRE_ALL=1` makes that a failure) and takes builds as arguments, `<version>[:<java options>]`. For the builds parsed by the compiler (`parser` `compiler`) it also runs `statements.sh` and `expressions.sh` (the agent started with `=expressions`) on the image it built (`SKIP_EXPRESSIONS=1` leaves them out); both take a whole image name as well as a `lucee/lucee` tag. In CI it is a job that is allowed to fail: the downloads are pre-release builds that Lucee may remove.
`test/branches/equivalence/run.sh [image] [testbox-dir]` checks that the Java analysis gives the answers of the CFML one (see its header).
`test/branches/offsets-corpus.sh` checks the offsets of the spans and conditions on real sources, on Lucee 5.3, 6.2, 7.1 and 8.0 (the first two parse with the engine's compiler), with the agent plain and started with `=expressions`: the text sliced by the offsets must be the text under line and column (`offsetcheck.cfm`), and the SHA-256 of the offsets of every file must be the one of 7.1, unless the engine says why (a statement it lists as not measured, or a file it cannot load: TestBox.cfc on 5.3). It runs the folders of the repository, and the sources of a TestBox checkout too when `TESTBOX_DIR` is its absolute path (CI has none): `TESTBOX_DIR=/abs/path/testbox test/branches/offsets-corpus.sh`.
`test/branches/stale.sh [image]` checks the stale-source rule (a file edited after the recording: `lines()` throws `lucee.coverage.page`, `branches()` and `partialLines()` are `[]`, `getBranchesNotMeasured()` is `[{line: 1, reason: "stale-source"}]`, `fileHits()` answers; an unchanged file as before), for the global instance, `forRequest( id )` and the trailing id, with both analyses (docker and the jar; Lucee 5.3 or later).

`test/branches/chain.sh [image]` checks the limit on a condition chain (`expression-too-long`: chains at the limit, one over and far over are generated, their neighbours stay measured, Java and CFML give the same), `MODE=expressions` (default), `agent` or `bundle`.

`test/branches/notprobed.sh [image]` checks that what the agent cannot probe is listed as `not-probed` (a generated page too large for the jump counters, one too large for the probes of its argument defaults, small ones that list nothing, and a recompile from a small source that clears it), `MODE=expressions` (default), `agent` or `bundle`.

`test/multimapping/run.sh [image]` checks a folder reachable through two mappings (the application's `/viaA` and the webroot's): the code runs through one, `Coverage` is built with the other, and the figures must be the same, summed when it ran through both (docker and the jars; `MODE=bundle|agent|expressions`, Lucee 5.3 only with the agent modes; `CFML_DIR=` and `LIBS_DIR=` run an older `cfml` or recorder to see the bug, see its header). `PAGE=bench.cfm?files=300` times `measure()` on generated files.

`test/filehits/run.sh [image]` checks `Coverage.fileHits(path)` and `Coverage.recompile(path)` (`MODE=agent` for the agent; the bundle is the default; both on Lucee 5.3 or later): `fileHits` equals `pageHitsOf(...)` on fixtures (script and tag pages, an inherited component with closures through two mappings, an interface, an empty component, a file with a BOM and an emoji), and `recompile` makes six rewrites in a second (modification date put back, a mapping that never inspects) read again.
`test/closingtext/run.sh [image]` checks the agent's `closingtext` patch (HTML that starts with `</`, see [docs/agent.md](docs/agent.md#a-text-that-starts-with-)): its pages write the same with the agent, with `closingtext=off` and with the bundle as on Lucee without any of them, and the line report is `expected-on.txt` with the patch, `expected-off.txt` without it.
`test/shared/run.sh [image ...]` runs the suites that run in a Lucee container (execprobe in all its modes, preagent, branches statements, expressions, defaults, stale, equivalence, filehits, per-request, multimapping, recorder, closingtext; not the CommandBox and TestBox ones, `test/docker.sh`, or `engines-70x.sh`) on one container per engine, restarted in place between the JVM option sets (about thirty JVM starts: the compiled pages are wiped at each, except the ones preagent needs kept; `boot`, `caps` and `concurrent` of the execution probe want a fresh JVM each), and prints one line per suite and the total (docker, `curl`, `jq` and the jars; exit status 1 when a suite fails). Each suite folder is a Tomcat context of its own, and the suites take the running server from `SHARED_URL=http://127.0.0.1:PORT/<folder>/` instead of starting a container. The suites that compare engines (`test/branches/engines.sh`, `expressions-engines.sh`, `offsets-corpus.sh`) are cut in two: each engine exports what it produced into `EXPORTS_DIR` (`COLLECT_DIR=` in the scripts), and the comparison runs once on Lucee 7.1 (`ANALYSE_DIR=`): in the 7.1 run, or in one more 7.1 container at the end; `--no-compare` skips it and `--compare` only does it (CI: one job per engine, then one that compares). `test/execprobe/run.sh` checks its answers with `CHECK=1` against `test/execprobe/expected-<engine major.minor>.txt` (`RECORD=1` rewrites the file of the engine: read the diff). The list of the JVM groups is in the header of the script.
`test/branches/astquirks-table.sh --check <contract.md>` compares the "known absent on" cells of the astQuirks table of the contract with the ones generated from the pins (exit status 1 and the two cells of each word that differ). It is a local check: the contract is not in this repository, so CI does not run it.

The scripts need `bash`, the usual Unix tools, `curl`, `jq` and Docker, and no other interpreter: what reads structures or compares rows is CFML, run in a Lucee container (`test/execprobe/check.cfm`, `test/branches/verdict.cfm`, `test/branches/offsets-corpus/compare.cfm`). `test/lib/no-py.sh` (in CI) fails when Python comes back.
`test/branches/preagent.sh` checks the `not-instrumented` rule for a page compiled before the agent (Lucee's class cache kept across the runs), with and without `pseudoconstructor=off`, and the `recompile()` of a page whose only logged statements are in a `static { }` block; run it on Lucee 7.0, 7.1 and 8.0, the engines that reuse the class cache with the agent (5.3 and 6.2 recompile the page, see [docs/agent.md](docs/agent.md#limits-compared-to-the-bundle)). `test/filehits/run.sh` also recompiles a page with a static block (agent).
`test/branches/astquirks-expected.txt` has, for each build the AST probe was run on, the words of `capabilities().astQuirks` that are present, absent or unknown: `statements.sh` checks them, and `test/branches/astquirks-table.sh` prints from it the column "known absent on" of the contract's table of section 3.7 (never write that column by hand: a new build is a new line of the file).

When you change the fixtures, a line number in a check is a line of a fixture file.

The recorder runs on every statement Lucee executes, so its hit path must stay cheap: `test/bench/run.sh` times a flat loop,
a deep recursion and a closure run from another file, with no recording, the bundle or the agent. Run it on two jars one after
the other (`test/bench/run.sh old bundle old.jar`, then the same with the new jar) when you touch `LineRecorder`,
`Hook` or `Recorder`: a hit must not walk the stack or allocate, that is worked out once per statement.

## Release

Push a tag `vX.Y.Z` on the default branch. The pipeline builds the zip with that version (it is also the bundle's OSGi
version), runs the integration matrix on it and attaches the zip, the two jars, the CommandBox module zip, the CycloneDX SBOM (built by `cyclonedxDirectBom`, which `dist` also puts in the zip) and `SHA256SUMS` to a GitHub Release (`.github/workflows/release.yml`), with a signed build provenance for each file.
Actions are pinned to commit SHAs (Dependabot proposes the updates) and the CommandBox test image to a digest. Never retag: a released zip is what
projects download by version.

## When TestBox or Lucee changes

- `bin/patch-testbox.sh` fails on purpose if the line it patches moved: update it and the integration test together.
- To support a new Lucee version, add it to `luceeMatrix` in `build.gradle` and to the `integration` matrix: a failure in `check.sh` on the script component
  means its offsets need a correction (see `scriptOffsetShift()` in `cfml/Coverage.cfc`).
- `ExecutableLines` depends on how Lucee emits `exeLogStart` calls. A new Lucee major is worth an integration run with
  `LUCEE_ENGINE=lucee@<version>` before anyone relies on it.
