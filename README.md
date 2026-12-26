# lucee-coverage

Line coverage, and on request branch coverage, for [Lucee](https://www.lucee.org) applications, without FusionReactor.

It records which statements Lucee executes, compares them with the statements each template *can* execute,
and writes a Cobertura report GitLab understands (covered lines in the merge request diff, a percentage
for the job), plus a plain summary. It works for any code that runs on the server: unit tests, smoke tests,
Cypress, a person clicking.

```
Total coverage: 32.79%
14609 of 44560 executable lines in 1049 files
```

## Development and CI only

The agent and the bundle are for development and CI, not for a production server: the agent replaces any execution log configured for the JVM, adds its packages to the OSGi boot delegation (any bundle on that JVM can then call the
coverage classes) and instruments every page; the bundle takes the server's execution log and records every statement of every request. Do not enable them on a production server. The calls that read a file or an export
(`fileHits`, `recompile`, `reportFromOffsets`) take paths chosen by your own tooling, not request input.

## What is in the release

`lucee-coverage-<version>.zip`:

| Path | What |
|---|---|
| `lucee-coverage.jar` | OSGi bundle: the recorder Lucee calls for every statement, and the line analysis |
| `lucee-coverage-agent.jar` | The same recorder as a `-javaagent`: no server configuration (see [the agent](docs/agent.md)) |
| `lucee-config.json` | The Lucee config that turns the recorder on |
| `bin/install-bundle.sh` | Installs the bundle in a stopped CommandBox server (backs the config up first; `--uninstall` takes the recorder out, puts the previous execution log back and keeps later changes) |
| `bin/patch-testbox.sh` | Lets TestBox use this instead of FusionReactor (optional) |
| `bin/offsets-to-report.sh` | Writes the reports from an `offsets.json` recorded elsewhere (see [usage](docs/usage.md#when-the-execution-log-is-not-yours-to-take)) |
| `cfml/Coverage.cfc` | Starts the recording, measures, writes `cobertura.xml`, `summary.txt`, `index.html` |
| `cfml/Decisions.cfc`, `cfml/Branches.cfc` | Branch analysis, used by `Coverage.cfc` at `level = "full"` (see [usage](docs/usage.md#branch-coverage)) |
| `cfml/TestBoxCoverageGenerator.cfc` | TestBox coverage generator on top of `Coverage.cfc` |

Releases are on the [GitHub Releases](../../releases) page: the zip, the two jars on their own, the [CommandBox module](docs/commandbox.md) zip, a CycloneDX SBOM (`lucee-coverage-<version>.cdx.json`, also in the zip) and `SHA256SUMS`.
Verify a download before using it: fetch `SHA256SUMS` from the same release and run `sha256sum -c --ignore-missing SHA256SUMS` (the files must be next to it), then check the signed build provenance, which proves the file came from this repository's release workflow: `gh attestation verify <file> --repo xdecock/lucee-coverage`.

## Quick start

1. Download the release, verify it (above) and unzip it.
2. Start your CommandBox server once, stop it, run `bin/install-bundle.sh [server name]`, start it again.
3. Map the components, record, report:

```cfml
// Application.cfc
this.mappings["/luceecoverage"] = "/path/to/unzipped/cfml";
this.mappings["/app"]           = expandPath("/path/to/project/src");   // the folder to measure
```

```cfml
coverage = new luceecoverage.Coverage(root = "/path/to/project", mapping = "/app", source = "src");
coverage.begin();
// ... anything that runs the code: include a page, run your specs, let Cypress browse ...
result = coverage.report("/path/to/project/coverage");   // struct: files, executable, covered, percent, skipped
```

`root/coverage/` now holds `cobertura.xml`, `summary.txt` and `index.html` (and `offsets.json` if you asked for it, see [usage](docs/usage.md#offsets-for-other-tools)). For a CI job, see
[docs/usage.md](docs/usage.md): TestBox, smoke tests and Cypress, and what to watch for in GitLab.

## Documentation

- [docs/usage.md](docs/usage.md): wiring it into CI (TestBox, an HTTP endpoint for smoke tests and Cypress, GitLab reports)
- [docs/how-it-works.md](docs/how-it-works.md): the mechanism, what the numbers mean, the limits
- [CONTRIBUTING.md](CONTRIBUTING.md): build, test, release

## Compatibility

Every pipeline runs the integration test on each engine below (`LUCEE_ENGINE`, CommandBox's `lucee@<major.minor>`
picks the latest patch; the versions in the last column are the ones the last full run resolved to).

| Lucee | `Coverage.cfc` (smoke tests, Cypress, any recording) | TestBox generator | Branch coverage | Tested on |
|---|---|---|---|---|
| 5.3, 5.4 | yes | no: Lucee cannot compile `TestBox.cfc` with the log on | statements; expressions with the agent (`=expressions`) | 5.3.12.1, 5.4.8.2 |
| 6.0 | yes | no: same | statements; expressions with the agent | 6.0.4.10 |
| 6.1 | yes | yes | statements; expressions with the agent | 6.1.2.47 |
| 6.2 | yes | yes | statements; expressions with the agent | 6.2.9.4 |
| 7.0 | not run | not run | statements (`astFromPath`); expressions partial, see [usage](docs/usage.md) | 7.0.6.10: the branch suites only (`statements.sh`, `expressions.sh`) |
| 7.1 | yes | yes | statements and expressions | 7.1.2.195 |
| 8.0 | not run (CI: lucee@8 added, TestBox skipped until a run shows it works) | not run | statements and expressions | 8.0.0.310: the branch suites only (`run.sh`, `expressions.sh`, `statements.sh`, equivalence), same results as 7.1 |

Branch coverage on Lucee 5.3 to 7.0.1.50, which cannot parse a source into a usable AST (no `astFromPath`, or one without positions: 7.0.0.296 to 7.0.1.50), is analysed in Java with the engine's own compiler: the decisions of the statements (`if`, `switch`, loops, `catch`) and, with the agent started with `=expressions`, the branches inside expressions (`&&`, `||`, `?:`, ternary) with their spans, as on 7.1 (most of them: the statements whose compiled code the model does not know, mostly a `finally`, are reported as not measured; `capabilities().parser` says `compiler` there, and there are no expressions in bundle mode).

Lucee 5 and 6.0/6.1 differ from 6.2 in two ways the scripts and components already handle: the config lives in
`lucee-server.xml` on Lucee 5 (`bin/install-bundle.sh` picks the format), and the offsets of script components (`.cfc`
without tags) are 10 characters off (compensated in `Coverage.cfc`). See [docs/how-it-works.md](docs/how-it-works.md#engine-differences).
The supported line is Lucee 7.1 and 8.0 (8.0.0.310 verified); 7.0 is partial as documented below, and an older engine (5.3 to 6.2) has the branches of its statements and, with the agent, of its expressions, as documented in [usage](docs/usage.md). Other versions are untested. Java 11 or later is required: the jars are compiled for it, and Java 8 cannot load them.

## Limits

Line coverage by default; branch coverage is opt-in (`level = "full"`, decisions only; the branches inside expressions need the agent started with `=expressions` and, from Lucee 5.3 on, are most of them measured, see [usage](docs/usage.md#branch-coverage)); a template that doesn't compile with the log on is *skipped*, not measured; hit counts
are statements, not exact executions. Details in [docs/how-it-works.md](docs/how-it-works.md#limits).

## License

[MIT](LICENSE).
