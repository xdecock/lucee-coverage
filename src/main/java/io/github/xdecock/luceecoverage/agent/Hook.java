package io.github.xdecock.luceecoverage.agent;

import io.github.xdecock.luceecoverage.Requests;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import io.github.xdecock.luceecoverage.Recorder;
import io.github.xdecock.luceecoverage.StatementLog;

/**
 * What the code {@link Transformer} writes into Lucee calls. It is loaded by the bootstrap class loader, which cannot
 * see Lucee's classes, so everything about Lucee goes through the class loader the caller passes: the execution log
 * Lucee gets is a class generated for Lucee's own {@code ExecutionLog} interface (see {@link GeneratedLog}), or, where that
 * cannot be done, a {@link Proxy} of it.
 */
public final class Hook {

    private static final LoaderCache<Object> FACTORIES = new LoaderCache<>(Object::getClass);
    private static final LoaderCache<Reflection> REFLECTION = new LoaderCache<>(r -> r.executionLog);
    private static final StackWalker PAGE_WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private Hook() {
    }

    /** Which pages get instrumented: {@code -javaagent:lucee-coverage-agent.jar=include=/a;/b,exclude=/a/lib} (see docs/agent.md). */
    private static final Filter FILTER = Filter.parse(System.getProperty("io.github.xdecock.luceecoverage.agent.args"));

    /**
     * Whether a page is compiled with the execution log calls: asked once per compilation, by the code the transformer writes
     * into Lucee's CFML transformer. Anything that goes wrong answers true: a page measured too much is better than a page lost.
     *
     * @return a Boolean (the caller is reflection)
     */
    public static Object accept(Object pageSource, Object classLoader) {
        try {
            boolean probes = Probes.enabled();
            boolean defaults = DefaultProbe.enabled();
            if (FILTER.isEmpty() && !probes && !defaults) {
                return Boolean.TRUE;
            }
            Reflection r = REFLECTION.computeIfAbsent((ClassLoader) classLoader, Reflection::new);
            String path = (String) r.displayPath.invoke(pageSource);
            Boolean accepted = FILTER.isEmpty() || FILTER.acceptsPath(path);
            if (probes) {
                String name = className(r, pageSource);
                if (name != null) {
                    if (!FILTER.isEmpty()) {
                        filtered(name, accepted);
                    }
                    if (accepted) {
                        expressionLines(name, path);
                    }
                }
            }
            if (defaults && accepted) {
                defaultLines(r, pageSource, path, (ClassLoader) classLoader);
            }
            return accepted;
        } catch (Throwable t) {
            if (!FILTER_FAILURE_REPORTED.getAndSet(true)) {
                System.err.println("lucee-coverage agent: the include/exclude filter failed, every page is instrumented: " + t);
            }
            return Boolean.TRUE;
        }
    }

    /** Reads the page's source for the lines that may hold an expression with a branch; a page that cannot be read keeps all its probes. */
    private static void expressionLines(String name, String path) {
        java.util.BitSet lines = null;
        try {
            java.nio.file.Path file = java.nio.file.Paths.get(path);
            if (java.nio.file.Files.isRegularFile(file)) {
                lines = ExpressionLines.scan(new String(java.nio.file.Files.readAllBytes(file), java.nio.charset.StandardCharsets.ISO_8859_1));
            }
        } catch (java.io.IOException | RuntimeException e) {
            // the page keeps its probes: it costs time, not figures
        }
        Probes.candidates(name, lines);
    }

    private static String className(Reflection r, Object pageSource) {
        try {
            return r.className == null ? null : (String) r.className.invoke(pageSource);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null; // the page keeps its probes
        }
    }

    /** Tells {@link DefaultProbe} where the page's source is (it logs the lines of the argument defaults); an engine whose version is unknown gets none. */
    private static void defaultLines(Reflection r, Object pageSource, String path, ClassLoader loader) {
        try {
            if (r.className == null) {
                return;
            }
            int shift = DefaultProbe.scriptShift(loader);
            if (shift < 0) {
                return; // the engine's version is not known: the offsets of a script component cannot be told
            }
            DefaultProbe.prepare((String) r.className.invoke(pageSource), path, null, shift);
        } catch (ReflectiveOperationException | RuntimeException e) {
            // the page gets no probe: its defaults stay unlogged, as Lucee compiles them
        }
    }

    /**
     * The names of the page classes the include and exclude folders left out, and of those they wanted: the agent started with "expressions" does
     * not put probes in a page left out (see {@link Probes}). A class name is relative to its mapping, so pages of two class loaders (two
     * applications, two mappings) can share one, and the compiler does not say which loader will define the class: a name is left out only while
     * every page compiled under it was, as the other mistake would take the probes of a page that is wanted.
     */
    private static final Set<String> LEFT_OUT = ConcurrentHashMap.newKeySet();
    private static final Set<String> WANTED = ConcurrentHashMap.newKeySet();

    /** What the filter answered for a page of this class name. */
    static void filtered(String className, boolean accepted) {
        (accepted ? WANTED : LEFT_OUT).add(className);
    }

    /** Whether the page class (its dotted name) belongs to a page that the include and exclude folders left out, and to no page they wanted. */
    static boolean isLeftOut(String className) {
        return !LEFT_OUT.isEmpty() && LEFT_OUT.contains(className) && !WANTED.contains(className);
    }

    private static final java.util.concurrent.atomic.AtomicBoolean FILTER_FAILURE_REPORTED =
        new java.util.concurrent.atomic.AtomicBoolean();

    /** Folders to instrument (all when none) and folders to leave out of them, as absolute paths. */
    static final class Filter {
        private final String[] include;
        private final String[] exclude;

        private Filter(String[] include, String[] exclude) {
            this.include = include;
            this.exclude = exclude;
        }

        /** {@code include=/a;/b,exclude=/c}: lists are separated by a semicolon, options by a comma. */
        static Filter parse(String args) {
            boolean unresolved = false;
            java.util.List<String> include = new java.util.ArrayList<>();
            java.util.List<String> exclude = new java.util.ArrayList<>();
            if (args != null) {
                for (String option : args.split(",")) {
                    if (option.trim().isEmpty()) {
                        continue;
                    }
                    if (option.trim().equals("expressions")) {
                        continue; // read by the Agent, see Probes
                    }
                    int eq = option.indexOf('=');
                    if (eq < 0) {
                        warn("ignored option without '=': " + option.trim());
                        continue;
                    }
                    String key = option.substring(0, eq).trim();
                    if (key.equals("pseudoconstructor")) {
                        continue; // read by the Agent, see PseudoConstructor
                    }
                    if (key.equals("freshlabels")) {
                        continue; // read by the Agent, see FreshLabels
                    }
                    if (key.equals("closingtext")) {
                        continue; // read by the Agent, see ClosingText
                    }
                    if (key.equals("defaults")) {
                        String value = option.substring(eq + 1).trim();
                        if (!DefaultProbe.isMode(value)) {
                            warn("ignored unknown value '" + value + "' of defaults (expected expressions, all or off): expressions it is");
                        }
                        continue; // read by DefaultProbe
                    }
                    if (!key.equals("include") && !key.equals("exclude")) {
                        warn("ignored unknown option '" + key + "' (expected include, exclude, pseudoconstructor, freshlabels, closingtext or defaults)");
                        continue;
                    }
                    for (String path : option.substring(eq + 1).split(";")) {
                        if (path.trim().isEmpty()) {
                            continue;
                        }
                        try {
                            String folder = Recorder.canonical(path.trim()).replace('\\', '/');
                            (key.equals("include") ? include : exclude).add(folder);
                        } catch (RuntimeException e) {
                            // a filter that cannot be applied as asked must not measure more than was asked
                            warn("cannot resolve the folder '" + path.trim() + "' of " + key + ": no page is instrumented");
                            unresolved = true;
                        }
                    }
                }
            }
            if (unresolved) {
                return new Filter(new String[] {"\0"}, new String[0]); // no path is under this folder
            }
            return new Filter(include.toArray(new String[0]), exclude.toArray(new String[0]));
        }

        private static void warn(String message) {
            System.err.println("lucee-coverage agent: " + message);
        }

        boolean isEmpty() {
            return include.length == 0 && exclude.length == 0;
        }

        /** Whether the page at the path is wanted: not when the path cannot be resolved. */
        boolean acceptsPath(String path) {
            String canonical;
            try {
                canonical = Recorder.canonical(path);
            } catch (RuntimeException e) {
                return false;
            }
            return accepts(canonical);
        }

        Boolean accepts(String path) {
            String p = path.replace('\\', '/');
            for (String folder : exclude) {
                if (within(p, folder)) {
                    return Boolean.FALSE;
                }
            }
            if (include.length == 0) {
                return Boolean.TRUE;
            }
            for (String folder : include) {
                if (within(p, folder)) {
                    return Boolean.TRUE;
                }
            }
            return Boolean.FALSE;
        }

        private static boolean within(String path, String folder) {
            return path.equals(folder) || path.startsWith(folder.endsWith("/") ? folder : folder + "/");
        }
    }

    /** An {@code ExecutionLogFactory}: its class and arguments are never used, {@link #log} replaces its getInstance. */
    public static Object factory(Object classLoader) {
        ClassLoader loader = (ClassLoader) classLoader;
        return FACTORIES.computeIfAbsent(loader, l -> {
            try {
                Class<?> log = l.loadClass("lucee.runtime.engine.ExecutionLog");
                return l.loadClass("lucee.runtime.engine.ExecutionLogFactory")
                    .getConstructor(Class.class, Map.class).newInstance(log, new HashMap<String, String>());
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    /**
     * Whether the log is a generated class (the default) or always the Proxy. {@code -Dlucee.coverage.generatedLog=false} (or the environment
     * variable {@code LUCEE_COVERAGE_GENERATED_LOG}) keeps the Proxy: to compare the two, or where the generated class is not wanted.
     */
    static volatile boolean generated = !"false".equalsIgnoreCase(System.getProperty("lucee.coverage.generatedLog", System.getenv("LUCEE_COVERAGE_GENERATED_LOG")));

    /** The recorder for one page context: a generated implementation of {@code lucee.runtime.engine.ExecutionLog}, or a proxy of it. */
    public static Object log(Object pageContext, Object classLoader) {
        ClassLoader loader = (ClassLoader) classLoader;
        try {
            Reflection r = REFLECTION.computeIfAbsent(loader, Reflection::new);
            Log log = new Log(pageContext, r);
            if (generated) {
                Object g = GeneratedLog.create(loader, r.executionLog, r.pageContextClass, r.currentPageSource, pageContext, log);
                if (g != null) {
                    return g;
                }
            }
            return Proxy.newProxyInstance(loader, new Class<?>[] {r.executionLog}, log);
        } catch (RuntimeException | LinkageError e) {
            // A Lucee that this agent does not understand: the requests must go on, only without coverage.
            if (!LOG_FAILURE_REPORTED.getAndSet(true)) {
                System.err.println("lucee-coverage agent: cannot record, this Lucee is not supported: " + e);
            }
            return noLog(loader, e);
        }
    }

    private static final java.util.concurrent.atomic.AtomicBoolean LOG_FAILURE_REPORTED =
        new java.util.concurrent.atomic.AtomicBoolean();

    /** An execution log that records nothing; when even Lucee's interface cannot be loaded there is nothing to build it on. */
    private static Object noLog(ClassLoader loader, Throwable cause) {
        try {
            Class<?> log = loader.loadClass("lucee.runtime.engine.ExecutionLog");
            return Proxy.newProxyInstance(loader, new Class<?>[] {log}, (proxy, method, args) -> {
                switch (method.getName()) {
                    case "hashCode":
                        return System.identityHashCode(proxy);
                    case "equals":
                        return proxy == args[0];
                    case "toString":
                        return "lucee-coverage agent execution log (disabled)";
                    default:
                        return null;
                }
            });
        } catch (ReflectiveOperationException | LinkageError e) {
            throw cause instanceof RuntimeException ? (RuntimeException) cause : new IllegalStateException(cause);
        }
    }

    private static final int MAX_LOOKUPS = 3;

    private static final class Reflection {
        final Class<?> executionLog;
        final Class<?> pageBase;
        final Method currentPageSource;
        final Method displayPath;
        /** PageContext.getCurrentPageSource() and PageSource.getRealpathWithVirtual(), or null where an engine has no such method */
        final Method runningPageSource;
        final Method virtualPath;
        /** PageSource.getClassName(), or null where an engine has no such method */
        final Method className;
        final Method loadPage;
        final Class<?> pageContextClass;
        final Map<Object, String> paths = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
        /** page source -> failed lookups of its class; after {@link #MAX_LOOKUPS} it is recorded by path and remembered */
        final Map<Object, Integer> failedLookups = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
        /**
         * page source -> class of its compiled page; only a class that was found is stored, a failed lookup is retried. The class
         * is held weakly: a page class reaches its page source, and a strong value would keep the key of this weak map alive.
         */
        final Map<Object, java.lang.ref.WeakReference<Class<?>>> pageClasses = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

        private static Method optional(ClassLoader loader, String type, String name) throws ClassNotFoundException {
            try {
                return loader.loadClass(type).getMethod(name);
            } catch (NoSuchMethodException e) {
                return null;
            }
        }

        Reflection(ClassLoader loader) {
            try {
                executionLog = loader.loadClass("lucee.runtime.engine.ExecutionLog");
                pageBase = loader.loadClass("lucee.runtime.Page");
                currentPageSource = loader.loadClass("lucee.runtime.PageContext").getMethod("getCurrentTemplatePageSource");
                displayPath = loader.loadClass("lucee.runtime.PageSource").getMethod("getDisplayPath");
                Method named = null;
                try {
                    named = loader.loadClass("lucee.runtime.PageSource").getMethod("getClassName");
                } catch (NoSuchMethodException e) {
                    // the pages of that engine keep their probes
                }
                className = named;
                runningPageSource = optional(loader, "lucee.runtime.PageContext", "getCurrentPageSource");
                virtualPath = optional(loader, "lucee.runtime.PageSource", "getRealpathWithVirtual");
                pageContextClass = loader.loadClass("lucee.runtime.PageContext");
                loadPage = loader.loadClass("lucee.runtime.PageSource").getMethod("loadPage", pageContextClass, boolean.class);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /**
     * The recorder for one page context, as the fallback: {@link #invoke} is what the {@link Proxy} of Lucee's interface calls. The
     * generated class ({@link GeneratedLog}) calls {@link #hit} directly; both end in the one {@link StatementLog#hit}.
     */
    private static final class Log extends StatementLog implements InvocationHandler {
        private final Object pageContext;
        private final Reflection r;

        Log(Object pageContext, Reflection r) {
            this.pageContext = pageContext;
            this.r = r;
            origin = Requests.Origin.here(); // the log is made when Lucee asks for it, on the thread that makes the page context
        }

        @Override
        protected Object pageContext() {
            return pageContext;
        }

        @Override
        protected Class<?> pageBase() {
            return r.pageBase;
        }

        @Override
        protected Class<?> loadedClass(Object source) {
            java.lang.ref.WeakReference<Class<?>> cached = r.pageClasses.get(source);
            Class<?> current = cached == null ? null : cached.get();
            if (current == null) {
                try {
                    Object loaded = r.loadPage.invoke(source, pageContext, false);
                    if (loaded != null) {
                        current = loaded.getClass();
                        r.pageClasses.put(source, new java.lang.ref.WeakReference<>(current));
                    }
                } catch (ReflectiveOperationException | RuntimeException e) {
                    // Not remembered: this hit is recorded by path and the next one tries again, a few times.
                    r.failedLookups.merge(source, 1, Integer::sum);
                }
            }
            return current;
        }

        @Override
        protected boolean lookupsGivenUp(Object source) {
            return r.failedLookups.getOrDefault(source, 0) >= MAX_LOOKUPS;
        }

        @Override
        protected String pathOf(Object source) throws Exception {
            String path = r.paths.get(source);
            if (path == null) {
                path = Recorder.canonical((String) r.displayPath.invoke(source));
                r.paths.put(source, path);
            }
            return path;
        }

        @Override
        protected Object runningSource() throws Exception {
            return r.runningPageSource == null ? null : r.runningPageSource.invoke(pageContext);
        }

        @Override
        protected String virtualPathOf(Object source) throws Exception {
            return r.virtualPath == null ? null : (String) r.virtualPath.invoke(source);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            switch (method.getName()) {
                case "start":
                    if (Recorder.active || Recorder.scratch) {
                        try {
                            hit(r.currentPageSource.invoke(pageContext), (Integer) args[0], (String) args[1]);
                        } catch (Throwable t) {
                            // Losing a hit is better than failing the request being measured.
                        }
                    }
                    return null;
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == args[0];
                case "toString":
                    return "lucee-coverage agent execution log";
                case "release":
                    // Lucee releases the log with its page context, after an abort or a timeout as well: the request's counters end here
                    released();
                    return null;
                default:
                    return null; // init, end
            }
        }
    }
}
