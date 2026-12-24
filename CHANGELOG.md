# Changelog

## Unreleased

### Added

### Changed
- **`bin/offsets-to-report.sh` works with sources under `/var/www`.** Its page is no longer mounted on the image's web root: a root of `/var/www` or under it made Docker refuse the mounts.

### Fixed
- **A closure inside an expression over the 200-operator limit lost its `if`, `switch`, loop and `catch` decisions**, with nothing to say so: only the analysis of the expression itself leaves such an expression out now. In the Java analysis, a function inside such an expression also counts again for `not-instrumented`.
- **A decision after a `try` on the same line took one of the jumps of the `try`**, and gave wrong figures: those are now matched where the
  `try` stands in the code.
- **Jumps recorded on Lucee 5 kept their order**: the `?:` whose left side is not a variable is compiled in place there, not in a method of its
  own as from 6.0 on, so an export of 5.3 is matched in the order of the code.
- **The right arm of a `?:` was low when the left side threw.** Lucee 6.0 and later takes the right side of `f() ?: d` when `f()` throws, without the null test the agent counted
  on, so the call was in neither arm (`a.nothing() ?: "d"` had `reached=0` although `d` was returned). The right arm is now counted where the right side starts. Lucee 5.3 and 5.4 throw
  the exception to the page, and count no arm, as before. Fixture `expressions/src/ElvisThrow.cfc`.
- **`bin/offsets-to-report.sh` changed the owner of everything in the output folder** (`chown -R`, as the root of its container): the reports are now copied out with `docker cp`, and the folder is not mounted.
- **A `?:` whose left side has branches of its own** (`(a ? b : c) ?: d`, `f(a && b) ?: d`, `(f() ?: b) ?: c`) was not measured: the jumps of the left side were not expected.
  A `?:` after a call, `new`, a literal or an other such `?:` is compiled in a method of its own, so its jumps come after the others of the statement: where a
  statement held more (`try { return f() ?: "d"; } ...`) the two arms could be given the counts of another jump. Fixture `expressions/src/Elvis.cfc`.
- **A page the agent could not probe was silent about its expressions**: a class that grows past the JVM method limit with the jump probes in it now lists its lines with an expression decision in `expressionUnmeasured`, with the reason `not-probed`.
- **A very long `&&` / `||` / ternary / `?:` chain no longer overflows the stack of the analysis**: an expression that nests more than 200 logical operators is not measured and its statement is listed by `getBranchesNotMeasured()` as `expression-too-long` (with `=expressions`); its lines and the other statements are measured as before. The CFML analysis, which overflowed at about 160 operands on the default stack, no longer recurses over an expression.
- **`Coverage` with `source = ""`** (the templates directly under `root`): every file was refused as "not a source of this project" (the path was compared with `root` and two slashes), nothing was measured by default and the pages were looked up under a cut path.
- **An `&&` / `||` / `?:` in the condition of an `if` whose body is on the same line** (`if ( a && b ) { return x; }`) was withheld as `jump-count-mismatch`: the `return` is the innermost statement of the line, so it took the jumps of the condition. A line is now owned by the innermost statement that has jumps of its own on it (both implementations). Still withheld, safely: a body on that line that has jumps too (`if ( a && b ) { x = c ? 1 : 2; }`). Reported by a consumer; fixture `expressions/src/OneLine.cfc`.

### Added
- **The branches inside expressions on Lucee 5.3 to 7.0.0.295** (`and`, `or`, ternary, `?:`, with `reached`, arm counts and spans, as on 7.1), with the agent started with `=expressions`. `LegacyTree` now maps the engine's operations (`OpBool`, `OpDecision`, `OpElvis`, `OpContional`, `OpNegate`, the casts, the literals, `Null`) into the nodes `Expressions` reads, and `BranchAnalysis` no longer stops at the statements on these engines. `capabilities()` there: `expressions` true (agent with `=expressions`, else `agent-not-started-with-expressions`), `spans` true, `limits` empty, `engine-without-ast` no longer given (it stays for 7.0.0.296 and 7.0.0.395, whose tree has no positions); `BranchAnalysis.statementsOnly()` is now `compilerParse()`. The jumps Lucee adds around a `try` are on another line on these engines when the last statement of a body or of the last `catch` is an `if` (the compiler ends the `if` at the next token after its brace): `Expressions` knows it from the `compilerTree` mark of the tree, so the `try` shapes are measured. What is not: a `return` in the `try` of a `try` / `finally`, and the statements whose jump count the model does not know, reported as not measured (`jump-count-mismatch`), never with another figure. Against 7.1: the fixtures (347 decisions) 346 on 6.2, 345 on 6.1, 343 on 5.3, 5.4 and 6.0; TestBox 2.4.8 `system/` 1,322 of 1,354 on 6.1 and 6.2 and 1,203 on 5.3, 5.4 and 6.0 (`TestBox.cfc`, 119, cannot be loaded there); no decision with another figure or other spans. The agent cannot run on Lucee 7.0.0.294 to 7.0.2.97 (the classes cannot be loaded from a page), so nothing is counted there. `test/branches/expressions.sh` runs the fixtures on 5.3 to 8.0 with a listing per kind of engine (`expected-compiler-*.txt`) and is in CI; `statements.sh` expects the new `capabilities()`. See [docs/java-analysis.md](docs/java-analysis.md#engines-without-astfrompath) and [the agent](docs/agent.md#branches-inside-expressions).
- **Branches of the statements on Lucee 5.3 to 7.0.0.295** (engines without `astFromPath`): the bundle and the agent parse a source with the engine's own compiler, by reflection (`LegacyParser`, `LegacyTree`: no Lucee type linked, no thread, nothing of the parse kept) into the tree `astFromPath` gives, and the same decision analysis runs on it. `capabilities()` there: `branches` true, `expressions` false with the new `expressionsReason` `engine-without-ast`, `spans` false, `astFromPath` false, `analysis` `"java"`; `apiVersion` stays 1 and the decisions have the shape and the counts of 7.x. A tree of a shape not known makes the file `analysis-failed`, not an error. `level = "full"` no longer throws on those engines. `test/branches/statements.sh` runs the fixtures with the agent on 5.3, 5.4, 6.0, 6.1, 6.2, 7.0, 7.1 and 8.0 and the listing is the same (7.0 apart, see the script), and it is in CI. The branches inside expressions stay 7.0.0.296+.
- `capabilities()` also returns `lucee` (the engine's version), `astFromPath`, `version` (the build version of lucee-coverage), `expressionsReason` (`""`, `agent-not-started-with-expressions`, `engine-without-ast`, `bundle-mode` or `no-agent`) and `analysis` (`"java"` or `"cfml"`: the implementation this instance runs, `auto` resolved). Additive and informational: `apiVersion` stays 1.
- Lucee 8.0 (8.0.0.310) is verified: `run.sh`, `expressions.sh` and the equivalence run pass unchanged and give the results of 7.1, and are in the matrix.
- **The branch analysis in Java** (Lucee 7.0.0.296+): `BranchAnalysis` and its `analysis` package, in the bundle and in the agent, port `Decisions.cfc`, `Branches.cfc`, `Expressions.cfc`, `Spans.cfc`, `StringExpressions.cfc` and the not-instrumented rule, and
  `Coverage.cfc` uses them by default (`new Coverage(..., analysis = "auto" | "java" | "cfml")`; the CFML components stay as the reference and the fallback for an engine that cannot parse from Java). Same answers (decisions, spans, counts, not-measured entries and reasons), about ten times faster:
  The fixes under "Fixed" apply to both implementations. TestBox's 163 `system/` files in about 1 s instead of 7 s or more; no thread of its own, nothing of the AST kept. `test/branches/equivalence/run.sh` compares both on 199 files and 3,617 decisions (no difference). See [docs/java-analysis.md](docs/java-analysis.md).
- **Branches, one file at a time** (contract with TestBox's provider): `Coverage.cfc` gets `capabilities()`, `lines(path)`, `branches(path)` and `getBranchesNotMeasured(path)` ([docs/usage.md](docs/usage.md#asking-for-one-file)),
  the decisions carry complete, trimmed `spans` (the part of the source an operand, a ternary result or a side of `?:` is, computed from the source text because the parser's end is short for a member access, a call or a literal) and come sorted by line;
  `PageHits.isInstrumented()` and `Coverage.captureId()` are new. `analyzeBranches()` returns the decisions sorted too.
- Branches: a `do { } while (c)` loop is a decision with a `body` arm (the iterations; the loop's own reach count is `n/a`, Lucee logs no position for it), and the `&&`/`||` of its condition are counted on the line of the condition, not on the line of the enclosing function.
- **The branches of a string expression are reported as not measured.** `<cfloop condition="a and b">` is evaluated by Lucee's interpreter at run time, so the page has no jump for the `and`: the line
  was silently absent from the branch figures. `analyzeBranches()` now lists it in `expressionUnmeasured` with `reason: "string-expression"` (and counts it in `expressionLinesNotMeasured`) when the condition holds `and`, `or`, `&&`, `||` or `?` outside a quoted string.
- **A budget for what a capture records.** A mutation run, or a server that generates code, can execute an endless number of distinct statements. The recorder now stops
  creating counters past a budget (by default heap/1000 statements, about a quarter of the heap at the roughly 250 bytes a statement costs, between 250 000 and 10 million; a budget you set is clamped to the same quarter of the heap, `Coverage.maxEntriesCeiling()`, with a line on stderr): the statements already recorded keep counting,
  the others are counted as dropped, and the run says so on stderr and as a `WARNING n hits were not recorded` line in `summary.txt`. Set it with `-Dlucee.coverage.maxEntries=<n>`,
  `LUCEE_COVERAGE_MAX_ENTRIES` or `Coverage.setMaxEntries(n)` (0 is the automatic budget); it can change while recording. `Coverage.entries()` and `Coverage.droppedHits()` read the figures. A statement with no room is remembered as dropped (at most a quarter of the budget, never fewer than 65 536), in a cache that forgets the least recently hit first, so over budget a hit costs what it costs under it and the cache follows the code when it moves.
- `test/recorder`: closures, a file compiled again and a thousand generated files, on Lucee 6.2 and 7.1 (CI job `recorder`).
- `test/recorder` also checks what a line report contains for tag islands, nested tag and script, 76 tag and script snippets and three components, on Lucee 6.1, 6.2 and 7.1. The rules (the text between tags, and what a line report leaves out: the statements of a component outside its functions, `else`, `case`, `catch`) are in [docs/usage.md](docs/usage.md#what-a-line-report-contains-tags-islands-script).

### Changed
- **The text between two tags is no longer a statement of the line report.** Lucee logs it (a newline, a space, a line of HTML) at its first character, which is on the line of the tag before it.
  A `<cfset>` followed by a newline reported 2 hits for one run, a closing `</cfif>`, `</cfloop>` or `</cfscript>` was an executable line, and a block of HTML that a `<cfif>` skipped was
  never an uncovered line. Now whitespace-only text is left out of the lines and of `offsets.json`, and a line of HTML is reported on the line of its first visible character, with the hits
  of the text. **The figures of template-heavy code move**: fewer executable lines (the closing tags and the lines between tags), tag lines count once, and skipped HTML is uncovered. Script code is
  unchanged; a tag component follows the template rules. The branch figures are the same; a branch arm that began with a newline now begins at its first tag (`then@52` is `then@57` in `test/branches/expected.txt`).

### Fixed
- Branch spans: a static access (`a::b`, `a.b::c`, `arguments.compiledClass::name`) as an operand had no span on Lucee 7.1, whose parser ends it right after the `::`; the span now runs to the end of the name (and over a `.name` or a call that follows), as on Lucee 8.0.
- Branch spans: a comment after an operand is no longer part of its span. Lucee 8.0 ends the node of an operand after the `// comment` of its line (TestBox `BaseSpec.cfc` line 1140 gave `1140:5-1140:92` where 7.1 gave `1140:5-1140:73`), and both engines ended the span of a call at the comment that follows it. A span now starts at its first token and ends at its last one, never on a blank or a comment (line, block, tag comment); a comment inside a span is kept, and the brackets and quotes in a comment no longer count. `Spans.conformance()` refuses a comment at an end, so the check on the text under a span catches this class of bug on every engine.
- `StringExpressions` (`.cfc` and Java port): a string expression whose literal carries no position was reported on line 0: the `?: lineOf(tag)` fallback never ran because `lineOf` returns 0, not null, and the Java port had no fallback. Both now use the line of the `cfloop` tag. Not reachable with parsed source (Lucee 7.1 and 8.0 always position the literal), only with a hand-built tree.
- **Spans: the brackets that enclose an operand are always part of it.** `a || ( b )` gave the right operand with its brackets, but `a || (` followed by a comment line and `b` gave it without them (`BaseSpec.cfc` 1114: the left operand of `||` was `(…)`, the right one `…`). Blanks and comments between the bracket and the operand are now skipped when the brackets are looked for (in `Spans.cfc` and `Spans.java`); a comment that holds a quote or a bracket keeps the old answer (the span is only kept when it is balanced).
- **An `else if (` whose condition starts on the next line** (and `else` then `if` on two lines, or a comment between them) is reported on the line of its `if`, with its executable line and the `&&`, `||` and `?:` of its condition. The parser gives an `else if` no position, so the decision and the line were put on the first line of the condition (`BaseSpec.cfc` 2011 was reported on 2012). `Decisions` and `Expressions`, in both implementations, read the source back from the start of the condition to the `if` keyword (blanks, brackets and comments skipped; anything else keeps the old line). `<cfelseif>` was right already.
- Branch spans: a member chain broken after the dot (`n.z.` then `w` on the next line) was cut before its last dot on Lucee 7.1 (its parser ends a member access at the first name); the span now runs to the last name, in `Spans.cfc` and the Java port. New fixtures (`Chain.cfc`, a CRLF copy, `chain.cfm`) check multi-line chains give the same spans on Lucee 7.1 and 8.0.
- `Expressions.cfc`: `variables.tryDepth--` in a `finally` failed on Lucee 5.3 ("variable [variables] doesn't exist"); it is a plain assignment now.
- `getBranchesNotMeasured()` no longer answers `not-instrumented` for a page with nothing executable (an interface, an empty component, a component of empty functions, or of pseudo-constructor assignments only: `this.name = "x"` is not logged by Lucee nor by the bundle (the agent logs it since the entry above: it is then a statement),
  nor is the empty component MockBox generates for a stub): such a page logs nothing because it has nothing to log, and is 0 of 0 with no entry. The reason stays for a page that has statements and no log calls (compiled before the agent, or loaded from Lucee's class cache); the source is parsed only for a page that logs nothing.
- TestBox 7.3: `bin/patch-testbox.sh` finds the place to patch (7.3 picks the generator in `loadCoverageGenerator()`), and `TestBoxCoverageGenerator` returns the `compileError` column that 7.3's `CoverageStats` selects. With 7.3.0 the generator works; the code browser still fails on Lucee until TestBox fixes `char()` (Ortus-Solutions/TestBox#246).
- Offsets that an earlier compilation of a file recorded, and that the page loaded now does not list (an edit, a mutant written over the same path), are no longer reported as its statements, and the hits left out are counted (`Coverage.staleHits()`, a `WARNING` line in `summary.txt`) so that nothing is lost silently. An offset both compilations list keeps its hits (same location): start a capture per version.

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
