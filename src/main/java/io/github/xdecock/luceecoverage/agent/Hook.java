package io.github.xdecock.luceecoverage.agent;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

import io.github.xdecock.luceecoverage.Recorder;
import io.github.xdecock.luceecoverage.Requests;

/**
 * What the code {@link Transformer} writes into Lucee calls. It is loaded by the bootstrap class loader, which cannot
 * see Lucee's classes, so everything about Lucee goes through the class loader the caller passes: the execution log
 * Lucee gets is a {@link Proxy} of Lucee's own {@code ExecutionLog} interface.
 */
public final class Hook {

    private static final Map<ClassLoader, Object> FACTORIES = new ConcurrentHashMap<>();
    private static final Map<ClassLoader, Reflection> REFLECTION = new ConcurrentHashMap<>();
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
            if (FILTER.isEmpty() && !probes) {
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
                    if (!key.equals("include") && !key.equals("exclude")) {
                        warn("ignored unknown option '" + key + "' (expected include, exclude or pseudoconstructor)");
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

    /** The recorder for one request: a proxy of {@code lucee.runtime.engine.ExecutionLog}. */
    public static Object log(Object pageContext, Object classLoader) {
        ClassLoader loader = (ClassLoader) classLoader;
        try {
            Reflection r = REFLECTION.computeIfAbsent(loader, Reflection::new);
            return Proxy.newProxyInstance(loader, new Class<?>[] {r.executionLog}, new Log(pageContext, r));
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
        /** PageSource.getClassName(), or null where an engine has no such method */
        final Method className;
        final Method loadPage;
        final Class<?> pageContextClass;
        final Map<Object, String> paths = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
        /** page source -> failed lookups of its class; after {@link #MAX_LOOKUPS} it is recorded by path and remembered */
        final Map<Object, Integer> failedLookups = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
        /** page source -> class of its compiled page; only a class that was found is stored, a failed lookup is retried */
        final Map<Object, Class<?>> pageClasses = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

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
                pageContextClass = loader.loadClass("lucee.runtime.PageContext");
                loadPage = loader.loadClass("lucee.runtime.PageSource").getMethod("loadPage", pageContextClass, boolean.class);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static final class Log implements InvocationHandler, Requests.Holder {
        private final Object pageContext;
        private final Reflection r;
        private volatile boolean released;
        /** the log is made when Lucee asks for it, on the thread that makes the page context */
        private final Requests.Origin origin = Requests.Origin.here();
        /** The counters of this log's request (per-request coverage), or null: the log records globally. Only the thread running the page context touches it. */
        private volatile Requests.Part part; // volatile: end() replaces it from another thread (the cap on open requests)
        private int attachTried; // the Requests.autoGeneration() of the last attempt, 0 = none

        @Override
        public Requests.Part requestPart() {
            return part;
        }

        @Override
        public void requestPart(Requests.Part p) {
            part = p;
        }

        @Override
        public Requests.Holder parentHolder() {
            return Requests.holderOf(Requests.parentOf(pageContext));
        }

        @Override
        public Requests.Origin origin() {
            return origin;
        }

        @Override
        public boolean isReleased() {
            return released;
        }

        @Override
        public void markReleased() {
            released = true;
        }

        @Override
        public boolean isTask() {
            return Requests.parentOf(pageContext) != null;
        }

        Log(Object pageContext, Reflection r) {
            this.pageContext = pageContext;
            this.r = r;
        }

        private void record(Object[] args) throws Exception {
            if (!Recorder.active) {
                return;
            }
            Object source = r.currentPageSource.invoke(pageContext);
            if (source == null) {
                return;
            }
            String id = (String) args[1];
            Requests.Part request = part;
            if (request == null && Requests.on && attachTried != Requests.autoGeneration()) {
                attachTried = Requests.autoGeneration();
                request = Requests.attach(this);
            }
            if (request != null && request.abandoned()) {
                request = null; // this thread started a new capture since: the statement is the new capture's, as its jumps are
            }
            if (request != null) {
                request.touch();
                Requests.Cell cell = request.site(source, id, (Integer) args[0]);
                if (cell != null) {
                    cell.inc();
                    return;
                }
                resolve(null, request, source, (Integer) args[0], id);
                return;
            }
            Recorder.State state = Recorder.state();
            LongAdder counter = state.site(source, id, (Integer) args[0]);
            if (counter != null) {
                counter.increment();
                return;
            }
            resolve(state, null, source, (Integer) args[0], id);
        }

        /**
         * The first hit of a statement (per current template): works out where it is recorded, remembers it, and records it.
         * The class that called exeLogStart is the compiled page of the file holding the statement. It differs from the
         * current template's page when a closure runs on behalf of another file: only then is the statement recorded by
         * class (the path would be the caller's). Everything else stays recorded by path, as before.
         */
        private void resolve(Recorder.State state, Requests.Part request, Object source, int position, String id) throws Exception {
            Class<?> page = PAGE_WALKER.walk(frames -> frames.map(StackWalker.StackFrame::getDeclaringClass)
                .filter(r.pageBase::isAssignableFrom).findFirst()).orElse(null);
            boolean known = true;
            if (page != null) {
                Class<?> current = r.pageClasses.get(source);
                if (current == null) {
                    try {
                        Object loaded = r.loadPage.invoke(source, pageContext, false);
                        if (loaded != null) {
                            current = loaded.getClass();
                            r.pageClasses.put(source, current);
                        }
                    } catch (ReflectiveOperationException | RuntimeException e) {
                        // Not remembered: this hit is recorded by path below and the next one tries again, a few times.
                        r.failedLookups.merge(source, 1, Integer::sum);
                    }
                }
                if (current != null && current != page) {
                    if (request != null) {
                        Requests.Cell cell = request.cell(page, position);
                        request.cache(source, id, position, cell);
                        cell.inc();
                        return;
                    }
                    LongAdder counter = state.counter(page, position);
                    state.cache(source, id, position, counter);
                    counter.increment();
                    return;
                }
                known = current != null || r.failedLookups.getOrDefault(source, 0) >= MAX_LOOKUPS;
            }
            String path = r.paths.get(source);
            if (path == null) {
                path = Recorder.canonical((String) r.displayPath.invoke(source));
                r.paths.put(source, path);
            }
            if (request != null) {
                Requests.Cell cell = request.cell(path, position);
                if (known) {
                    request.cache(source, id, position, cell);
                }
                cell.inc();
                return;
            }
            LongAdder counter = state.counter(path, position);
            if (known) {
                state.cache(source, id, position, counter);
            }
            counter.increment();
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            switch (method.getName()) {
                case "start":
                    try {
                        record(args);
                    } catch (Throwable t) {
                        // Losing a hit is better than failing the request being measured.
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
                    Requests.released(this);
                    return null;
                default:
                    return null; // init, end
            }
        }
    }
}
