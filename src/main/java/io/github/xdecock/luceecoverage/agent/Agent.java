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
        boolean pseudoConstructor = true;
        boolean freshLabels = true;
        boolean closingText = true;
        if (args != null) {
            for (String option : args.split(",")) {
                expressions |= option.trim().equals("expressions");
                pseudoConstructor &= !option.replace(" ", "").equalsIgnoreCase("pseudoconstructor=off");
                freshLabels &= !option.replace(" ", "").equalsIgnoreCase("freshlabels=off");
                closingText &= !option.replace(" ", "").equalsIgnoreCase("closingtext=off");
            }
        }
        // Lucee 7.0.0.294 to 7.0.2.97 call every Java object from CFML through a class it generates, in a class loader whose
        // parent is the OSGi one: for a class of the boot class path (ours, once appended above) the generated class cannot
        // resolve it and Coverage.start() fails with a NoClassDefFoundError. Boot delegation makes our package visible to the
        // OSGi class loaders. The page classes of the "expressions" mode call the counters of the agent package directly.
        delegate("io.github.xdecock.luceecoverage");
        if (expressions) {
            delegate("io.github.xdecock.luceecoverage.agent");
        }
        inst.addTransformer(new Transformer(expressions, pseudoConstructor, freshLabels, closingText));
    }

    /**
     * Adds a package to the framework's boot delegation, which it reads when Lucee starts (after this method).
     * Keeps what the user may have set.
     */
    static void delegate(String pkg) {
        String key = "org.osgi.framework.bootdelegation";
        String current = System.getProperty(key);
        if (current == null || current.trim().isEmpty()) {
            System.setProperty(key, pkg);
            return;
        }
        for (String entry : current.split(",")) {
            if (entry.trim().equals(pkg)) {
                return;
            }
        }
        System.setProperty(key, current + "," + pkg);
    }
}
