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
calls the log returned by `Config.getExecutionLogFactory()`. The agent is a `ClassFileTransformer` that replaces three
method bodies as Lucee loads its classes (`premain`, no retransformation):

| Class | Method | Becomes |
|---|---|---|
| every concrete class of `lucee.runtime.config` that declares it (`ConfigImpl`, `ConfigWebImpl`, `SingleContextConfigWeb`) | `getExecutionLogEnabled()` | `return true` |
| the same | `getExecutionLogFactory()` | a factory built by the agent |
| `lucee.runtime.engine.ExecutionLogFactory` | `getInstance(PageContext)` | the agent's recorder |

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
- **It rewrites Lucee's own classes.** A Lucee version that renames or restructures those three methods makes the agent
  do nothing (the transformer matches by name and descriptor) rather than fail; the integration matrix is what tells
  you. Only Lucee 5.3 to 7.1 are tested.
- **It overrides a configured execution log**, including the debugging one, for the whole JVM.
- **JVM flag, not a server setting.** Whoever starts the JVM must pass it (a Docker `JAVA_TOOL_OPTIONS`, CommandBox's
  `jvmArgs`, Tomcat's `CATALINA_OPTS`). The agent prints nothing when it works; a missing or non-loading jar fails the
  JVM start.
- **Java 11 and later** (the agent is compiled for 11; Java 8 is untested).
