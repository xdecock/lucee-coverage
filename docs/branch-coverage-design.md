# Branch coverage: design

Status: implemented (tasks 1 to 5 below). Task 6, the rest of the documentation, and a run on real applications are open. The probe below was run on Lucee 7.1.2.195 before the implementation.

## Goal

Report which *decisions* (`if`/`else if`/`else`, `switch`/`case`, loops, `try`/`catch`, and their tag forms) took each of
their arms during a run, next to the line coverage the tool already gives, without new runtime instrumentation.

Not a goal: expression-level branches (`a && b`, `a ? b : c`, `a ?: b`, `a?.b`). Lucee does not log those as statements,
so the recorder never sees them (see Limits).

## The idea

The recorder already counts, per source offset, how many times Lucee ran each statement. A decision's arms are
statements, so their hit counts say which arms ran:

| Construct | Arm | Count of that arm |
|---|---|---|
| `if (c) {A} else {B}` | then / else | hits of the first statement of `A` / of `B` |
| `if (c) {A}` (no else) | then / implicit else | hits of `A`'s first statement / hits of the `if` minus that |
| `else if` / `<cfelseif>` | the nested decision | hits of the parent `if` minus the parent's then-arm hits (it has no log entry of its own) |
| `switch` / `<cfswitch>` | each `case`, `default` | hits of the first statement of its body |
| `for`, `while`, `<cfloop>` | body entered | hits of the first statement of the body (0 = never entered) |
| `do { } while (c)` | body | hits of the first statement of the body (the iterations; 0 = never reached). How often the loop was reached is not known |
| `try` / `catch` | catch body | hits of the first statement of the `catch` body |

An arm is *covered* when its count is above 0; a decision is `covered arms / arms`. The AST gives the structure (which
statement is an arm, and its source range). The hit counts and the executable offsets are what `Coverage` already holds.

## Probe (Lucee 7.1.2.195)

Fixture components run through the released recorder; offsets compared with `astFromPath()`.

`Calc.cfc` (`sign` called with 5, 5, -3):

| Offset | Source | Log hits | AST node at that offset |
|---|---|---|---|
| 65 | `if (n > 0)` | 3 | `IfStatement` 65 |
| 92 | `return 1` | 2 | `ReturnStatement` 92 |
| 142 | `return -1` (inside `else if`) | 1 | `ReturnStatement` 142 |
| 171 | `return 0` | 0 (never logged) | `ReturnStatement` 171 |

The log offsets are the AST offsets. The nested `else if (n < 0)` has no log entry and no position of its own, as
predicted: 3 evaluations of the outer `if` minus 2 then-hits = 1 evaluation of the `else if`, whose arm `return -1`
ran once, so its implicit else (`return 0`) is uncovered, which is right.

`Mix.cfc` (`run` called three times): `switch` 3 hits with arm bodies 2 (`a`), 1 (`b`) and the default never logged;
`for` 3 entries with a body at 6 hits (the iterations); `while` 3 entries and its body never logged; `try` 3, its
`if` 3 with the `throw` arm never logged, and a final `if/else` at 3 with arms 2 and 1. `tags.cfm` (`n` = 1 then 3):
`<cfif>/<cfelseif>/<cfelse>` arms 0 / 1 / 1, `<cfswitch>` case and default 1 / 1, `<cfloop>` body 4 hits (1 + 3).

Verified since: the export (task 1) on Lucee 5.3.12.1 gives the same offsets for `Calc.cfc` (65, 92, 142, 171) as the
7.1 AST, once the script-component shift is removed, so old engines can be joined with a 7.1+ parse.

Verified since, on 7.1 with the fixtures of `test/branches`:

- Script statements are positioned in the AST (an expression statement such as `out = "A"` is an `AssignmentExpression`
  with the offset Lucee logs), so an arm is found from its first statement node. Blocks have no position, and neither
  has the `else if` (a nested `IfStatement`) or a `do`/`while` loop's own node.
- In tag templates `<cfif>`, `<cfelseif>` and `<cfelse>` are flat siblings in one tag body. Lucee does not log the
  `cfelseif`/`cfelse` tags; the first statement it logs in such an arm is the whitespace text right after the tag
  (or the first tag, when there is none). `cfcase`/`cfdefaultcase` and `cfcatch` bodies work the same way.
- Braceless arms (`if (x) y = 1; else y = 2;`) and a `do`/`while` first in an arm are resolved: the arm starts at the first
  statement of the arm that is in the logged offsets, going into the body of a node that has none.
- Stacked cases (`case 1: case 2: body`): the empty ones have no statement, so they are not measurable.

Verified on every engine of the matrix (5.3 to 8.0), for script and tag components and templates: see task 5.

## Architecture

Recording does not change and keeps working on every engine the tool supports. The AST function exists only from
Lucee 7.0.0.296 (`astFromPath()`, `astFromString()`), so branch analysis cannot run inside a 5.x or 6.x server.

1. **Export (in the measured server):** `Coverage.cfc` writes, per measured file, the executable offsets and the hit
   counts keyed by offset (the data `lineHits` collapses into lines today), as JSON, next to the Cobertura file.
2. **Analyse (on a Lucee 7.1+ or 8.0):** a script reads that JSON and the sources, parses each source with
   `astFromPath()`, finds the decisions and arms, applies the table above and writes the branch results.
   When the measured server is itself 7.1+, step 2 can run in the same request.
3. **Report:** per line `branch="true" condition-coverage="50% (1/2)"` in the Cobertura file, a branch percentage in
   `summary.txt` and the HTML report. GitLab's merge-request view shows line coverage; whether it shows branch
   information is not verified and should be checked first.

## Limits

- **Decision level only.** `if (a && b)` is one decision (taken / not taken), not two. Expression branches would
  need a different hook (Lucee's execution log is statement-level) or source rewriting through the AST.
- **Empty arms** (`else {}`) have no statement to count: they are reported as not measurable, not as uncovered.
- **`do`/`while`** has one arm, its body, on the line of the first statement of the body: Lucee gives the loop no position, so how often it was reached is
  `n/a` and the arm only says whether the loop ran (its hits are the iterations). The `finally` block produces no decision.
- **An arm that starts inside a do-while** (its first statement runs once per iteration): the arm's hits only say that it ran, so
  the counts derived from them (the implicit else, an `else if`) are reported as not measurable instead of being wrong.
- **Loops:** "body entered" is known; "ran zero times on some runs" is not (the counts are summed over runs).
- **A throw ends an arm early**: only the arm's *first* statement is used, so later throws do not matter.
- **Tags log two statements per tag** (`ExpressionStatement` and `CFMLTag` offsets in the probe); the first
  executable offset in the arm range is what counts, hit counts across template styles are not comparable (already
  stated in `how-it-works.md`). The whitespace between two tags, which Lucee also logs as a statement, is left out
  of the offsets, so the first offset of an arm is its first tag, not the newline before it.

## Engines

The existing integration matrix (Lucee 5.3 to 7) runs a fixture app on each engine; the branch fixture would join it.
Two things to check there: the script-component offset shift (10 characters on Lucee 5 and 6.0/6.1) must be removed
from the log offsets before joining them with AST offsets; and engines without the AST can still run steps 1 and 3
if the analysis ran elsewhere, by exporting from the old engine and analysing on 7.1+ (the sources are the same).

## Why not a JaCoCo agent

Tried first, on the unit tests of a large production application and on TestBox's own suite (Lucee 5.3 to 8.0). JaCoCo works on Lucee's
generated classes but counts JVM jumps: raw branch totals are about 3 to 4 times the number of CFML decisions
(6,260 of 31,078 raw against 3,143 of 9,914 after filtering lines the AST says hold no condition, on that application), and
for the same specs raw totals differ by up to 27% between engines. Bridging that needs the same AST pass plus a
scaling guess, a second agent, class dumping and path mapping (`/cfc/X.cfc` back to a source file). The statement
route gives exact decision-level counts from data this tool already has. JaCoCo remains the way to count expression
branches if that is ever wanted.

## Validation plan

1. A branch fixture with known arm counts (the `Calc` and `Mix` shapes above, plus tag forms) in `test/fixtures`,
   checked in `test/check.sh`, on every engine in the CI matrix.
2. TestBox's own suite as a real-world run, since the integration test already installs TestBox: branch totals for
   `testbox/system` must be stable across engines. (Under JaCoCo, filtered totals for that suite were within 4% across
   5.4, 6.2 and 8.0; this approach should be exact.)
3. `astFromPath()` parse rate on real code: 1040 of 1042 files of a large application and 215 of 215 TestBox files
   parse on 7.1 and 8.0; failures must be reported as unanalysed files, not hidden.

## Tasks

1. ~~Export raw offsets and hits from `Coverage.cfc` (JSON), keep `lineHits` unchanged.~~ Done: `report(outputDir, true)` writes `offsets.json`; see [usage](usage.md#offsets-for-other-tools).
2. ~~Decision finder over the AST (script and tag forms), with unit fixtures.~~ Done: `cfml/Decisions.cfc`, checked by `test/branches/run.sh` on Lucee 7.1 (fixtures in `test/branches/src`).
3. ~~Arm counting from hits (table above), including the derived `else if` and implicit-else counts.~~ Done: `cfml/Branches.cfc`, listed in `test/branches/expected.txt`.
4. Cobertura `condition-coverage`, `summary.txt` and HTML branch figures; check how GitLab displays them. Output done (`report(..., withBranches)`, `analyzeBranches()`, see [usage](usage.md#branch-coverage)); how GitLab displays it is still to be checked on a merge request.
5. ~~Run it on every engine of the matrix; resolve the script offset shift for the join.~~ Done: `test/branches/engines.sh` records the fixtures on Lucee 5.3, 5.4, 6.0, 6.1, 6.2, 7.0, 7.1 and 8.0, exports `offsets.json`, and a 7.1 analyses each export: all eight give the same decisions and arm counts (`expected.txt`). The shift is already removed in the export, so the join needs nothing more. It runs in CI as the `branches-engines` job.
6. ~~Update `how-it-works.md` ("Line coverage only") and `usage.md`.~~ Done.
