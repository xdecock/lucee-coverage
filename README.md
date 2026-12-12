# lucee-coverage

Line coverage for [Lucee](https://www.lucee.org) applications, without FusionReactor.

It records which statements Lucee executes, compares them with the statements each template *can* execute,
and writes a Cobertura report GitLab understands (covered lines in the merge request diff, a percentage
for the job), plus a plain summary. It works for any code that runs on the server: unit tests, smoke tests,
Cypress, a person clicking.

```
Total coverage: 32.79%
14609 of 44560 executable lines in 1049 files
```

## What is in the release

`lucee-coverage-<version>.zip`:

| Path | What |
|---|---|
| `lucee-coverage.jar` | OSGi bundle: the recorder Lucee calls for every statement, and the line analysis |
| `lucee-config.json` | The Lucee config that turns the recorder on |
| `bin/install-bundle.sh` | Installs the bundle in a stopped CommandBox server |
| `bin/patch-testbox.sh` | Lets TestBox use this instead of FusionReactor (optional) |
| `cfml/Coverage.cfc` | Starts the recording, measures, writes `cobertura.xml`, `summary.txt`, `index.html` |
| `cfml/TestBoxCoverageGenerator.cfc` | TestBox coverage generator on top of `Coverage.cfc` |

Releases are published to this project's package registry (Deploy > Package registry, `lucee-coverage`).

## Quick start

1. Download and unzip the release.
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

`root/coverage/` now holds `cobertura.xml`, `summary.txt` and `index.html`. For a CI job, see
[docs/usage.md](docs/usage.md): TestBox, smoke tests and Cypress, and what to watch for in GitLab.

## Documentation

- [docs/usage.md](docs/usage.md): wiring it into CI (TestBox, an HTTP endpoint for smoke tests and Cypress, GitLab reports)
- [docs/how-it-works.md](docs/how-it-works.md): the mechanism, what the numbers mean, the limits
- [CONTRIBUTING.md](CONTRIBUTING.md): build, test, release

## Compatibility

Tested on Lucee 6.2.3 and TestBox 7.2.2 (the integration test runs both on every pipeline). The execution log hook
exists since Lucee 4.2, but other Lucee versions are not tested here: the class that reads each page's bytecode depends on
the instrumentation Lucee generates. The Java package and bundle name keep the `io.github.xdecock.luceecoverage` prefix.

## Limits

Line coverage only (no branches); a template that doesn't compile with the log on is *skipped*, not measured; hit counts
are statements, not exact executions. Details in [docs/how-it-works.md](docs/how-it-works.md#limits).
