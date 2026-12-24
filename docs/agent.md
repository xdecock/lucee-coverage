# The Java agent

`lucee-coverage-agent.jar` records the same statements as the OSGi bundle, but it is switched on with a JVM flag instead
of Lucee's configuration:

```sh
java -javaagent:/path/to/lucee-coverage-agent.jar ...        # CommandBox: jvmArgs="-javaagent:/path/to/lucee-coverage-agent.jar"
```

No bundle to install, no `.CFConfig.json` or `lucee-server.xml` to edit, no start / stop / install / start dance, no `jq`.
`Coverage.cfc` and `TestBoxCoverageGenerator.cfc` are used exactly as with the bundle. Use one or the other, not both.

## How it works

Lucee compiles an `exeLogStart` call before every statement only when `Config.getExecutionLogEnabled()` is true, and
calls the log returned by `Config.getExecutionLogFactory()`. The agent is a `ClassFileTransformer` that rewrites four
methods, and one test inside two others, as Lucee loads its classes (`premain`, no retransformation):

| Class | Method | Becomes |
|---|---|---|
| every concrete class of `lucee.runtime.config` that declares it (up to Lucee 7.x `ConfigImpl`, `ConfigWebImpl`, `SingleContextConfigWeb`; on Lucee 8 `ConfigImpl` no longer exists and they are `ConfigWebImpl` and `ConfigServerImpl`) | `getExecutionLogEnabled()` | `return true` |
| the same | `getExecutionLogFactory()` | a factory built by the agent |
| `lucee.runtime.engine.ExecutionLogFactory` | `getInstance(PageContext)` | the agent's recorder |
| `lucee.transformer.cfml.tag.CFMLTransformer`, in the methods that take a `PageSource` | the call of `getExecutionLogEnabled()` | that answer combined with the include/exclude filter (see [below](#only-instrument-your-own-code)) |
| `lucee.transformer.bytecode.util.ExpressionUtil`, in `doLog` and `call_Log` | the test `indexOf(methodName, "call") != -1` | the same test, true for `initComponent` too: the statements outside the functions of a component are logged (see [below](#the-statements-outside-the-functions-of-a-component)) |

The recorder is a `java.lang.reflect.Proxy` of Lucee's own `ExecutionLog` interface, created from the class loader that
loaded Lucee, so the agent has no compile-time dependency on Lucee and no generated class to define. The recorded state
and `Coverage` (the class CFML calls) are the same code as the bundle's (`Recorder`, `Coverage`, `ExecutableLines`), and so is `BranchAnalysis`, the Java branch analysis ([java-analysis.md](java-analysis.md)): it finds Lucee's parser (`AstUtil`) by reflection in the class loader of the page, since the agent links no Lucee type.

Details that cost a debugging session each:

- **Boot classpath.** Lucee's OSGi class loaders only see `java.*` from the boot classpath, so the injected code cannot
  use `invokestatic` on an agent class: it finds the hook with `Class.forName(name, true, null)` and calls it by reflection
  (once per request, not per statement). The agent jar is appended to the bootstrap search path so that `createObject("java",
  "...Coverage")` from CFML resolves too. The JVM then prints `Sharing is only supported for boot loader classes because bootstrap classpath has been appended`: harmless (class data sharing is off for the application classes).
- **Boot delegation (Lucee 7.0.0.294 to 7.0.2.97).** Those builds call every Java object from CFML through a class they generate (`lucee.invoc.wrap.v4.*`), defined in a class loader whose parent is Lucee's OSGi core loader when the target class has no loader (a class of the boot class path, which is what the appended agent jar is). The OSGi loader sees only `java.*` of the boot class path, so the generated class cannot resolve `Coverage` and the first call of CFML fails with `NoClassDefFoundError: io/github/xdecock/luceecoverage/Coverage` (caused by `ClassNotFoundException` in `DynamicClassLoader.loadClass`). Lucee 7.0.2.98 stopped using the generated classes by default (LDEV-6107: `-Dlucee.dynamic.invocation`, default `false`; set it to `true` and every build has the problem). The agent therefore adds `io.github.xdecock.luceecoverage` (and, with `=expressions`, `io.github.xdecock.luceecoverage.agent`) to the framework's `org.osgi.framework.bootdelegation` system property before Lucee starts, keeping what is already in it. The pages' own hooks never needed it: they use `Class.forName(name, true, null)`.
- **ASM.** The agent embeds its own ASM, relocated to `io.github.xdecock.luceecoverage.shaded.asm`. Lucee ships its own
  copy (its compiler is built on it) and the agent jar is on the boot classpath, where an unrelocated `org.objectweb.asm`
  would win over Lucee's; relocation avoids the conflict. ASM 9.7 reads class files up to Java 23.
- **Same instrumentation as the bundle.** The `exeLogStart` calls are Lucee's own, so the offsets, the script component
  shift and the 64 KB method limit are exactly as described in [how it works](how-it-works.md).

## The statements outside the functions of a component

Lucee wraps a statement in `exeLogStart` / `exeLogEnd` only when `ExpressionUtil.doLog(bc)` is true, and `doLog` (like `call_Log`, which
writes the call) asks that the name of the method being generated contains "call": `StringUtil.indexOfIgnoreCase(name, "call") != -1`.
The statements of a component outside its functions (`this.x = 1`, `variables.x = 1`, `property`, an `if`, `for`, `switch`, `try` or ternary
in the body, a `<cfset>` or `<cfif>` in a `<cfcomponent>`: the pseudo-constructor) are emitted in `initComponent(PageContext, ComponentImpl,
boolean)`, which has no "call" in its name, so Lucee never logged them: a component made of them reported no executable line, and its `if` / loop
decisions had `reached=-1` and arms at 0 although they had run.

The agent rewrites the test of both methods to `indexOf(name, "call") & (name.equals("initComponent") - 1)`: the answer stays `-1` (not found)
for every method but `initComponent`, which gets `0` and passes. There is no jump in the added instructions, so the stack map frames of the class are
untouched. Pseudo-constructor statements then count like any other: they are in `lines()`, in the line reports, and their decisions have real
counts.

- **All or nothing.** `doLog` and `call_Log` must each hold exactly one `ldc "call"` immediately followed by a
  `StringUtil.indexOfIgnoreCase*(String, String)` call (`indexOfIgnoreCase` up to Lucee 6.2, `indexOfIgnoreCaseNoCheck` from 7.1; the two
  names are accepted at either site). Anything else (a site missing or twice, another needle, another descriptor, an instruction between the two,
  a class that does not parse) and the class is left exactly as Lucee compiled it, with one line on stderr
  (`lucee-coverage agent: the statements of a component outside its functions will not be logged: ... left unchanged`). Rewriting one site
  only is what made a first attempt fail on Lucee 6.2 (`Inconsistent stackmap frames`, every page a 500).
- **`Coverage.pseudoConstructorLogged()`** (and `capabilities().pseudoConstructorLogged`) says whether the running agent does it: `false` for
  the bundle, for `pseudoconstructor=off` and for an engine whose class was left alone, `true` otherwise (before the first page is compiled, which
  loads the class, it is the intention, not yet a fact).
- **Switch it off** with `-javaagent:lucee-coverage-agent.jar=pseudoconstructor=off` (combined with the other options by a comma): Lucee then
  behaves as it always did, and so do the figures.
- **A hit count is a number of instantiations.** A pseudo-constructor line runs once for every instance created (`new`, `createObject`);
  a child that `extends` a parent runs the parent's pseudo-constructor too, so the parent's lines are credited once for every child instance as well.
  It says "this ran" and how many instances it ran for: it is not comparable with the count of a function's line.
- **The line totals rise.** Every statement of a component's body is now an executable line: a project with configuration-heavy components
  (`this.x = ...`, properties) has more executable lines, and the covered and the total move together; if a pipeline gates on a percentage, read
  the first run after the change as a new baseline.
- **Cost.** The statements are logged like any other, so a component whose pseudo-constructor has many statements costs one recorder call per
  statement at each instantiation. A component with a 10-statement pseudo-constructor instantiated 200 000 times (Lucee 7.1, recording, three pinned
  cores, the same jar with and without `pseudoconstructor=off`, six rounds alternating the two, 24 repetitions of each, the first 8 left out): about 1.73 µs
  an instance against 1.33 µs, the logged one 1.36 times the time of the other (median of the rounds' ratios; rounds from 1.06 to 1.36, the machine was shared:
  read it as "about +0.4 µs for ten statements", the cost of a logged statement). Without a pseudo-constructor nothing changes.
- **Still not logged:** `static { }` blocks (Lucee compiles them outside `initComponent`) and the default values of arguments (`function f(a = g())`:
  the expression is evaluated outside any statement). They have no line in `lines()`.
- **The class cache.** A page compiled before the agent has no calls, and still has none: `getBranchesNotMeasured()` lists it as
  `not-instrumented` when it has a statement the agent logs, which since this change includes a component with nothing but statements outside
  its functions (with the bundle, or `pseudoconstructor=off`, it is still 0 of 0).

## Only instrument your own code

By default Lucee compiles the log calls into every page it compiles: the application, but also the test framework, the specs
and vendored libraries. Each of those statements costs a call to the recorder when it runs, and the calls make compiling slower
and the compiled methods bigger. The agent can be told which pages to instrument:

```sh
java -javaagent:/path/to/lucee-coverage-agent.jar=include=/app/src,exclude=/app/src/vendor ...
```

- `include`: absolute folders, separated by a semicolon (`include=/app/src;/app/lib`). Only pages under them are instrumented.
  Without `include`, every page is.
- `exclude`: absolute folders left out of the included ones (or out of everything, without `include`).
- The options are separated by a comma. Folders are compared after resolving symbolic links, so give the real path.
- **Changing `include` or `exclude` needs an empty class cache.** Whether a page has the log calls is decided when Lucee
  compiles it, and Lucee may reuse a class it compiled earlier. After widening the filter, pages that were left out keep
  no calls (they report no executable line); after narrowing it, pages compiled earlier keep recording. Clear Lucee's compiled
  classes (the `cfclasses` folders of the web and server contexts) when the options change.
- A page outside the folders is compiled without the log calls: it costs nothing to run, less to compile, and it cannot hit
  the 64 KB method limit because of the calls. It has no statements as far as `Coverage` is concerned.

**The folders must cover everything `Coverage` measures** (its `source`, `include` and `exclude`): a page the agent left out is
reported with no executable line, with nothing to say that it was not measured. Keep the agent's list at least as wide as the
report's.

On Lucee 7.1 with a flat loop, a closure run from another file and a deep recursion, the agent with everything instrumented
took 220, 369 and 243 ms; with the pages excluded 119, 221 and 267 ms, which is what the same code takes with no agent
(155, 242, 278). Compiling 900 pages cold took 14.1 s with everything instrumented and 9.5 s with the pages excluded. In a test
run the saving is that of everything that runs outside the folders: TestBox itself and the specs, for one.

**TestBox on Lucee 5.3, 5.4 and 6.0.** Those engines cannot compile `TestBox.cfc` with the log calls (see
[how it works](how-it-works.md)). With `include` folders that leave TestBox out, its pages are compiled without them and the
problem does not arise: the TestBox scenario of the integration matrix passes there in the `agent-include` mode.

This is a feature of the agent only. The bundle is configured as Lucee's execution log, and Lucee calls the log for every statement
of every page that was compiled with the calls: there is no moment where the bundle can tell Lucee to skip a page. It works on
Lucee 5.3 to 7.1 (the integration matrix has an `agent-include` mode that checks that a component outside the folders has no
statement, and that the others still have).

## Branches inside expressions

`-javaagent:/path/to/lucee-coverage-agent.jar=expressions` also counts the branches Lucee's execution log cannot see: the
test of a ternary (`a ? b : c`), each operand of `&&` and `||`, and the left side of `?:`. They are one statement for the
log, so nothing else can tell their arms apart. With the argument, the agent rewrites the compiled pages: before each
conditional jump of the bytecode it writes a call that gets a copy of the jump's operands and counts which way the jump
goes. The jump itself, the stack frames and the behaviour of the page are untouched.

With `report(..., withBranches = true)` (see [usage](usage.md#branch-coverage)) these branches are added to the figures of
their file, one decision per ternary and per operand, with the two outcomes as arms. Which jump is which comes from the
parse of the source: `Expressions.cfc` compiles the AST in the head the way Lucee does and compares the number of jumps it
expects in each statement with the jumps of the class. When they differ (a construct whose compilation it does not know), the
statement is left out and counted in `summary.txt` ("N lines with expression branches could not be measured").

What it costs and what it does not do:

- **Time.** The specs of TestBox ran about twice as long, and the report 3 times (it parses every file); use it for the coverage run only.
- **Only functions that can have such a branch are probed.** When Lucee compiles a page, the agent reads its source for a `?`, `&&`, `||`, `and` or `or`
  (a text search: it also finds them in a string or a comment, which only costs probes). A function with a conditional jump on none of those lines gets no probes,
  one that has is probed whole (the analysis compares the jumps of a statement with the source's), and a page that cannot be read keeps all its probes. The figure above was
  measured before this; the cost on ordinary code is now within the noise of a benchmark, but it was not measured again on the specs of TestBox.
- **The counts of a jump are not atomic.** Two threads going through one jump at the same moment can lose a count: a way that was taken is never reported as not taken, but
  the number can be low under concurrency. The statements' counts are exact.
- **`include` and `exclude` apply.** `=expressions,include=/app/src` puts the calls only in the pages of those folders (the filter that leaves
  a page out of the execution log leaves it out of this too: the probes of vendor code and of the test framework would only cost time and memory).
  As for the log calls, the filter is applied when Lucee compiles a page: clear the compiled classes after changing it.
- **Memory.** Every jump costs about 100 bytes (not counted in the recorder's budget). They are released when a page is compiled again, and with the class loader that defined them.
- **64 KB methods.** A page that grows past the JVM limit with the calls in it is left as Lucee compiled it (its expressions are not measured; the statements still are). The lines with an expression decision are then listed in `expressionUnmeasured` with the reason `not-probed`.
- **`?:`.** The left side may hold branches of its own (`(a ? b : c) ?: d`, `f(a && b) ?: d`, an other `?:`). Lucee drops the `?:` and its right side
  when the left side is a boolean (`(a && b) ?: c`, a comparison, `!a`): only the operands are branches then.
- **`?:` and a left side that throws.** Lucee 6.0 and later compiles a left side that is not a variable (a call, say) in a method of its own that catches
  `java.lang.Exception` and takes the right side, without the null test being passed. The agent counts the right arm where the right side of that method starts,
  so it has the null results and the exceptions alike. That method is recognised by its name, signature and handler (`agent/ElvisHandlers.java`): a `try` of
  the page is never counted as an arm. Lucee 5.3 and 5.4 compile no handler and throw the exception to the page: neither arm is counted there, and none was
  taken. An `Error` is not caught on any engine.
- **Not measured:** `?.` (a runtime lookup, there is no jump), the
  header of a `for`. An expression in a string attribute (`<cfloop condition="a and b">`; cfscript has no such loop, `while` is compiled) is evaluated by
  Lucee's interpreter, so the page has no jump for its `and`, `or`, `&&`, `||` or `?`: the line is reported as not measured, an `expressionUnmeasured` entry with
  `reason: "string-expression"` (`cfml/StringExpressions.cfc`; a condition without such an operator has no branch and is not listed). Lucee 7.0's AST has no alternate of its own for a ternary (LDEV-5977, `capabilities().limits` has `ternary-spans`, found by a probe, fixed in 7.1.2.130): a statement whose ternary holds an `&&`, `||`, `?:` or another ternary is left out there, and a ternary has no spans.
- **Try and catch.** Lucee adds jumps of its own around a `try`: one after the body, one per typed `catch`, two after the last
  `catch`, and one before each `return` for every `try` it is in. The ones after the body and the last `catch` are on the line where
  the last statement ends, which is the line of the next token when it has no semicolon. `Expressions.cfc` knows these, so a
  ternary, `&&`, `||` or `?:` in a try body or a catch is measured (`test/branches/expressions/src/Try.cfc`, `Rest.cfc`). A
  `finally` is not: its body is compiled once per way out of the `try` (and more with a `return`, so the counts of the copies do not
  add up to the executions), so a decision inside a `finally` has several jumps and is left out (`Fin.cfc` pins this). The tag
  `<cftry>` was not checked either: a statement that carries the jumps of a try does not match and is left out. On Lucee 5.3 to 7.0.1.50
  (the sources parsed by the engine's compiler) the jumps of a try are the same, except where they are: the compiler ends an `if` at the
  next token after its closing brace, so when the last statement of a body or of the last `catch` is an `if`, the jump after the body is
  on that line (the `catch` line, or the closing brace of the try), not on the last statement inside the `if` as on 7.1
  (`Expressions` knows it from the `compilerTree` mark of the tree; `Rest.cfc` and `Try.cfc` pin it). A body that ends with a loop, a `switch` or a
  `try` is not matched there either (as on 7.1). The one shape that 7.1 measures and these engines do not is a `return` in the `try` of a
  `try` / `finally`: the engine adds a jump of the `finally` there, so a decision in that `return` has one jump more than the model expects and is
  left out (`jump-count-mismatch`; `Fin.cfc` line 30: the figure of every other decision is unchanged). The cause is the compiler's line numbering, not a different tree: the jump is the `Abort.isAbort` test of the handler around the body, which these compilers number with the line of the body's last statement (the `return`) and 7.1 with the line of the `finally`. The same on Lucee 5.3 to 6.2, 7.0.0.294 to 7.0.1.50 and, with `astFromPath`, 7.0.1.100 to 7.1.2.80 (identical jumps; 7.1.2.81 and later number it with the `finally`, checked on 7.0.7.3, 7.1.0.0, 7.1.0.100, 7.1.0.204, 7.1.1.17, 7.1.2.0, 60, 68, 77, 79, 80: withheld; 7.1.2.81, 86, 95, 112, 129, 130, 195 and 8.0: measured). `capabilities().limits` has the word `try-finally-return` on those builds (a table of builds, see [limits and quirks](usage.md#limits-and-quirks)); the statement is still left out by its jump count, not by the word.
- **Tag loops.** `<cfloop array=...>`, `collection=` and `list=` add jumps before and after their body, which are known
  (`loops.cfm`). The numeric loop (`from=` / `to=`), `condition=` and `query=` add more, and are not modelled: a decision on the
  line of such a tag is left out.
- **Dead code.** Lucee compiles nothing for what follows a `return` in the same block, so those statements have no jumps.
- **Left out because the count of jumps is not the one of the model** (counted in `summary.txt`): the forms above, and a shape not
  seen yet. A statement is only reported when its jumps are the ones the model expects, so the cost of a shape that is not known
  is that statement, not a wrong figure. On TestBox's own `system` folder, no statement is left out.
- **`null`.** A `null` literal is a jump with full null support and a variable without: a statement matches in either case.
- **Engines.** The agent counts the jumps on Lucee 5.3 to 8.0, and `test/branches/expressions-engines.sh` has a 7.1 analyse what each
  engine exported (`offsets.json` carries the `jumps` of a file when the agent counted them). On 7.1 and 8.0 the listing is exactly the expected
  one. **On Lucee 5.3 to 7.0.1.50 (no `astFromPath`, or one without usable positions) the analysis runs in the engine** from the tree of its own compiler (`LegacyTree`, see
  [java-analysis](java-analysis.md#engines-without-astfrompath)): the decisions of `and`, `or`, the ternary and `?:`, with their counts and spans, are those of 7.1
  (fixtures: 346 of 347 on 6.2 (and the same listing on 7.0.0.294 to 7.0.1.50), 345 on 6.1, 343 on 5.3, 5.4 and 6.0, none with another figure; the others are listed as not measured or, for a function
  the engine cannot run, `reached=0`), TestBox 2.4.8's `system/`: 1,322 of 1,354 on 6.1 and 6.2, 1,203 on 5.3, 5.4 and 6.0 (119 of the difference is
  `TestBox.cfc`, which those engines cannot load with the log on; no other figure). `capabilities()` there has `expressions` and `spans` true when the agent runs with
  `=expressions`. The AST of Lucee 7.0 (`astFromPath`, 7.0.1.100 to 7.0.x) has no alternate for a ternary, see `limits`: its figures are listed in `expected-ternary-spans.txt`.
  The statements left out are the shapes the model does not know, the `finally` ones in particular.
  Cost of the probes on these engines, roughly (a loop of 3 million iterations with five conditional jumps each, best of 8 runs, two rounds, in Docker; the figures move by a factor of two from one run to the next): the agent without `=expressions` 1.1 to 1.9 s on 5.3, 6.2 and 7.1, with `=expressions` 1.6 to 3.6 s, so about 1 to 2.5 times, the same on 5.3 and 6.2 as on 7.1: the probes cost the same on the old engines. On the real specs it is not measurable at this precision.
  The analysis uses the parser of Lucee 7.0.1.100+ (`astFromPath`) or the engine's own compiler (an engine before 7.0.0.296, and 7.0.0.296 to 7.0.1.50 whose `astFromPath` tree has no usable positions: see [the Java analysis](java-analysis.md#engines-without-astfrompath)).
  An agent jar older than this change cannot call its own classes from CFML on Lucee 7.0.0.294 to 7.0.2.97 (`recorder` is `blocked`, see the boot classpath note above): use the current jar.
- **Bundle mode** does not count them: it needs the agent.

## Per-request coverage

The execution log Lucee gets is built **per page context** (`ExecutionLogFactory.getInstance(pc)` when Lucee initialises it, `release()` when it releases it: also after an `abort`, a timeout or an error), so the log object is the natural owner of a request's
counters. [Usage](usage.md#per-request-coverage) has the calls; this is how the agent does it, and what was measured.

- **Which request an event belongs to** (no map, no thread-local on the statement path): the `Hook.Log` of a page context holds a `Requests.Part` (plain field). A statement event reads that field; when it is null (the feature is off, or this
  log has no request) the event goes to the global counters exactly as before. The `exeLogStart` receiver is the page context's own log, so the page context identifies the request for free. The thread that runs the log is remembered (a
  `Thread.currentThread()` compare per event, no lookup) so that the jump probes of `=expressions`, which are static calls from the page class with no page context, can find the request: the part is bound to the thread in a `ThreadLocal`, read
  once per jump, only while the feature is on (`Requests.on`, a volatile flag).
- **Tasks.** A `cfthread` or parallel closure runs on a page context cloned from its parent (`PageContextImpl.getParentPageContext()`, present on Lucee 5.3 to 8.0, found by name by reflection). At its first event the child's log asks for the parent's
  log (`PageContextImpl.getExecutionLog()`, Lucee 7.1 and later, else the private field `execLog`) and joins its request. The child's counters are its own (one writer) and are merged into the request's report when the task's log is released.
- **Explicit begin/end** finds the log of the caller's page context the same way (`getPageContext()` is passed by `Coverage.cfc`; `Coverage.beginRequest( id )` alone uses the log that last recorded on the thread). It puts a fresh part in the log and puts
  the previous one back at the end, so an explicit request inside an automatic one, or nested, works; `begin` and `end` must run on the thread of the request.
- **Fold at the end, not dual-write.** A part is added to the global counters (`Recorder.State`) when it ends, once (a flag under a lock), and merged into the request's report. The alternative, every event updating the request's and the global counter, costs the
  global path plus the request's (measured below) and keeps the shared structure the feature is meant to avoid; the price of folding is that the global report is complete only when the requests have ended, which `stop()` and `requestsRunning()` handle
  ([usage](usage.md#when-the-global-report-is-complete)).
- **Counters.** A counter is a `long` written with an opaque store by its one thread (no fence, no atomic) and read by whoever reports: a read while the thread runs can be low, never corrupt. The maps from path or page class to counters are `ConcurrentHashMap`s
  that only the request's thread writes (they are read by reporters), the per-statement site cache is a plain `HashMap` that only that thread touches and that is dropped when the part ends (it holds page sources: it must not outlive the request).
- **Memory.** A part holds one counter per distinct statement the request ran (about 200 bytes), bounded by `maxRequestEntries`, and, in `=expressions`, 4 KB for each 256 jumps of the pages it ran. When it ends it is merged into the request's report (the part
  is garbage); reports are capped in number, age and size (usage). The jump counters of the JVM are not per request: the global ones, `Probes`, stay what they were and receive each part's jumps when it is folded (only for the capture the part began in).
- **Modes.** The agent (statements, with or without `=expressions`) and the bundle (`LineRecorder`, statements; it counts no jump) both support it; the integration suite runs it on both. Not supported: a log that is not the agent's or the bundle's (a configured debugging log
  replaced by the agent has no requests).
- **Limits.** A request that begins and ends on different threads is not supported (explicit `begin`/`end`; automatic is unaffected: the part is found through the log). Lucee 5.3 and 6.x have no `getExecutionLog()`: the private field is read. A page context that a request creates
  and that is not a child (a new request to itself through `cfhttp`) is another request.

## Reading one file's hits, and recompiling it

`Coverage.fileHits(path)` and `Coverage.recompile(path)` work the same with the agent and the bundle: they look the file's pages up in the mappings of the calling
request (no page class to give) and read or reset what the recorder holds, see [usage.md](usage.md#reading-the-hits-of-a-file-without-a-page-class-filehits-and-recompile).
With the agent, `recompile` also relies on the per-source caches of the hook: it drops every remembered counter of the capture (they are rebuilt by the next hit of each
statement, one stack walk each), because the cache is keyed by the template that ran, which a recompilation keeps. A file recompiled this way is recorded by its new page
class from the first request (the hook still remembers the old class of the template, so the statements of the new page are recorded by class, which `fileHits` adds). Verified
with the agent on Lucee 5.3 to 8.0 (`test/filehits/run.sh`, `MODE=agent`).

## What was verified

The integration test (`MODE=agent`, see [CONTRIBUTING.md](../CONTRIBUTING.md)) runs the fixture app through the agent
and applies the same checks as the bundle, on Lucee 5.3, 5.4, 6.0, 6.1, 6.2 and 7.1 (the TestBox scenario on 6.1 and later).
The results of the last local run are in the CI matrix of this repository.

## Limits, compared to the bundle

- **Pages compiled before the agent may not be measured.** Lucee can keep compiled classes in a cache on disk and load
  them at the next start without recompiling. A cached class has no `exeLogStart` calls, and the agent cannot add them: the
  calls carry source offsets that only Lucee's compiler knows. This is the same constraint as with the bundle (start from an
  empty class cache, as a fresh CI server has). One check on Lucee 6.2 with CommandBox: compile the fixture pages without the
  agent, restart with it, and the pages were still fully measured, so the cache was not reused there; the other engines were
  not checked. Unlike the bundle, there is no "config applied too late" case: the agent is active from the first compile.
- **It rewrites Lucee's own classes.** A Lucee version that renames or restructures those methods makes the agent
  do nothing (the transformer matches by name and descriptor) rather than fail; for `ExpressionUtil` it also says so on stderr, and a change to the transformer's methods turns
  the include/exclude filter off without a message; the integration matrix is what tells
  you. Lucee 5.3 to 7.1 are tested by the integration matrix, and 8.0 (8.0.0.310) by the branch suites.
- **It overrides a configured execution log**, including the debugging one, for the whole JVM.
- **JVM flag, not a server setting.** Whoever starts the JVM must pass it (a Docker `JAVA_TOOL_OPTIONS`, CommandBox's
  `jvmArgs`, Tomcat's `CATALINA_OPTS`). The agent prints nothing when it works; a missing or non-loading jar fails the
  JVM start.
- **Java 11 and later** (the agent is compiled for 11 and uses Java 9+ APIs: Java 8 cannot load it).
