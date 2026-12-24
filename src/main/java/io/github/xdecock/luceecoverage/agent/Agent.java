package io.github.xdecock.luceecoverage.agent;

import java.io.File;
import java.lang.instrument.Instrumentation;
import java.util.jar.JarFile;

/**
 * {@code -javaagent:lucee-coverage-agent.jar}: turns Lucee's execution log on without any server configuration.
 * Keep this class free of references to the rest of the agent: it is loaded by the system class loader, the rest
 * by the bootstrap one (see below), and the two must not end up with separate copies of the recorded state.
 */
public final class Agent {

    private Agent() {
    }

    public static void premain(String args, Instrumentation inst) throws Exception {
        File jar = new File(Agent.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        // Lucee's classes live in OSGi class loaders that only see the boot classpath of the JVM: the hooks the
        // transformer writes into them, and the Coverage class CFML loads, must be there.
        inst.appendToBootstrapClassLoaderSearch(new JarFile(jar));
        // The options reach the Hook (the bootstrap copy of it) through a system property: see Hook.accept().
        if (args != null && !args.isEmpty()) {
            System.setProperty("io.github.xdecock.luceecoverage.agent.args", args); // spelled out: see the note on this class
        }
        boolean expressions = false;
        if (args != null) {
            for (String option : args.split(",")) {
                expressions |= option.trim().equals("expressions");
            }
        }
        if (expressions) {
            // The page classes are loaded by OSGi class loaders that do not delegate to the boot class path for our
            // package: the counters the probes call (see Probes) must be named in the framework's boot delegation,
            // which the framework reads when Lucee starts, after this method.
            String key = "org.osgi.framework.bootdelegation";
            String delegated = "io.github.xdecock.luceecoverage.agent";
            String current = System.getProperty(key);
            System.setProperty(key, current == null || current.isEmpty() ? delegated : current + "," + delegated);
        }
        inst.addTransformer(new Transformer(expressions));
    }
}
