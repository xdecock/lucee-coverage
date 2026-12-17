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
        inst.addTransformer(new Transformer());
    }
}
