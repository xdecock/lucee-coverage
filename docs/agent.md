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
methods as Lucee loads its classes (`premain`, no retransformation):

| Class | Method | Becomes |
|---|---|---|
| every concrete class of `lucee.runtime.config` that declares it (`ConfigImpl`, `ConfigWebImpl`, `SingleContextConfigWeb`) | `getExecutionLogEnabled()` | `return true` |
| the same | `getExecutionLogFactory()` | a factory built by the agent |
| `lucee.runtime.engine.ExecutionLogFactory` | `getInstance(PageContext)` | the agent's recorder |
| `lucee.transformer.cfml.tag.CFMLTransformer`, in the methods that take a `PageSource` | the call of `getExecutionLogEnabled()` | that answer combined with the include/exclude filter (see [below](#only-instrument-your-own-code)) |

The recorder is a `java.lang.reflect.Proxy` of Lucee's own `ExecutionLog` interface, created from the class loader that
loaded Lucee, so the agent has no compile-time dependency on Lucee and no generated class to define. The recorded state
and `Coverage` (the class CFML calls) are the same code as the bundle's (`Recorder`, `Coverage`, `ExecutableLines`).

Details that cost a debugging session each:

- **Boot classpath.** Lucee's OSGi class loaders only see `java.*` from the boot classpath, so the injected code cannot
  use `invokestatic` on an agent class: it finds the hook with `Class.forName(name, true, null)` and calls it by reflection
  (once per request, not per statement). The agent jar is appended to the bootstrap search path so that `createObject("java",
  "...Coverage")` from CFML resolves too. The JVM then prints `Sharing is only supported for boot loader classes because bootstrap classpath has been appended`: harmless (class data sharing is off for the application classes).
- **ASM.** The agent embeds its own ASM, relocated to `io.github.xdecock.luceecoverage.shaded.asm`. Lucee ships its own
  copy (its compiler is built on it) and the agent jar is on the boot classpath, where an unrelocated `org.objectweb.asm`
  would win over Lucee's; relocation avoids the conflict. ASM 9.7 reads class files up to Java 23.
- **Same instrumentation as the bundle.** The `exeLogStart` calls are Lucee's own, so the offsets, the script component
  shift and the 64 KB method limit are exactly as described in [how it works](how-it-works.md).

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
log, so nothing else can tell their arms apart. With the argument, the agent rewrites every compiled page: before each
conditional jump of the bytecode it writes a call that gets a copy of the jump's operands and counts which way the jump
goes. The jump itself, the stack frames and the behaviour of the page are untouched.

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
- **64 KB methods.** A page that grows past the JVM limit with the calls in it is left as Lucee compiled it (its expressions are not measured; the statements still are).
- **Not measured:** `?.` (a runtime lookup, there is no jump), expressions in string attributes (`<cfloop condition="...">`), the
  header of a `for`. Lucee 7.0's AST is wrong for a nested ternary, so those lines are left out there.
- **Bundle mode** does not count them: it needs the agent.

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
  do nothing (the transformer matches by name and descriptor) rather than fail, and a change to the transformer's methods turns
  the include/exclude filter off without a message; the integration matrix is what tells
  you. Only Lucee 5.3 to 7.1 are tested.
- **It overrides a configured execution log**, including the debugging one, for the whole JVM.
- **JVM flag, not a server setting.** Whoever starts the JVM must pass it (a Docker `JAVA_TOOL_OPTIONS`, CommandBox's
  `jvmArgs`, Tomcat's `CATALINA_OPTS`). The agent prints nothing when it works; a missing or non-loading jar fails the
  JVM start.
- **Java 11 and later** (the agent is compiled for 11 and uses Java 9+ APIs: Java 8 cannot load it).
