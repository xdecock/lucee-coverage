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

## The recording is per JVM

The recorder is static, so it sees every request the server handles, whoever sends it. That is why one `begin()` before
Cypress and one `report()` after it measure what the browser tests reached, and why a smoke test runner and the
application it calls can be separate Lucee applications on the same server.

## Pages must be compiled with the log on

A page compiled before the log was configured has no `exeLogStart` calls and measures as empty. Start from an empty
class cache (a fresh CI server does).

## What the numbers mean

- A line is *executable* when Lucee emitted at least one statement for it. Lines Lucee does not instrument (a
  pseudo-constructor assignment, a closing tag, a comment) are not counted.
- *Hits* count executed statements on the line, not executions of the line: a tag such as `<cfset>` is logged as two
  statements, so a line of a tag template can show twice the iterations. Read "hits > 0" as covered, and do not compare
  hit counts across template styles.
- `percent` is covered lines over executable lines, over the measured files only.

## Paths

Report paths are relative to `root` and use the canonical path of each file. When a folder is also reachable through
a symlink (a `20` alias of `src`, for example), both resolve to the same canonical path, so the file is measured once,
under the real folder. Every `filename` in the Cobertura file is then relative to the repository, which is what GitLab
needs to match files in the merge request diff.

## Limits

- **64 KB methods.** With the log on, Lucee emits two to three times the bytecode per statement. A template whose
  `call()` method nears the JVM's 64 KB limit stops compiling ("Method too large"). `Coverage.cfc` lists it as
  `SKIPPED` in `summary.txt` and carries on; the fix is to split the template into includes. One caveat when splitting:
  `<cfimport>` is per template, so every include that uses an imported tag prefix needs its own.
- **Line coverage only.** No branch coverage.
- **Memory.** The recording is a map in the JVM; it grows with the number of distinct statements executed, not with the
  number of requests.
- **Overhead.** Every statement calls the recorder when recording. Use it in test runs, not in production.
