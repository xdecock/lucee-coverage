package io.github.xdecock.luceecoverage.agent;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

import io.github.xdecock.luceecoverage.Recorder;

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
            if (FILTER.isEmpty()) {
                return Boolean.TRUE;
            }
            Reflection r = REFLECTION.computeIfAbsent((ClassLoader) classLoader, Reflection::new);
            return FILTER.accepts(Recorder.canonical((String) r.displayPath.invoke(pageSource)));
        } catch (Throwable t) {
            if (!FILTER_FAILURE_REPORTED.getAndSet(true)) {
                System.err.println("lucee-coverage agent: the include/exclude filter failed, every page is instrumented: " + t);
            }
            return Boolean.TRUE;
        }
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
            java.util.List<String> include = new java.util.ArrayList<>();
            java.util.List<String> exclude = new java.util.ArrayList<>();
            if (args != null) {
                for (String option : args.split(",")) {
                    if (option.trim().isEmpty()) {
                        continue;
                    }
                    int eq = option.indexOf('=');
                    if (eq < 0) {
                        warn("ignored option without '=': " + option.trim());
                        continue;
                    }
                    String key = option.substring(0, eq).trim();
                    if (!key.equals("include") && !key.equals("exclude")) {
                        warn("ignored unknown option '" + key + "' (expected include or exclude)");
                        continue;
                    }
                    for (String path : option.substring(eq + 1).split(";")) {
                        if (path.trim().isEmpty()) {
                            continue;
                        }
                        String folder = Recorder.canonical(path.trim()).replace('\\', '/');
                        (key.equals("include") ? include : exclude).add(folder);
                    }
                }
            }
            return new Filter(include.toArray(new String[0]), exclude.toArray(new String[0]));
        }

        private static void warn(String message) {
            System.err.println("lucee-coverage agent: " + message);
        }

        boolean isEmpty() {
            return include.length == 0 && exclude.length == 0;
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
     * The recorder for one request: an {@code lucee.runtime.engine.ExecutionLog} that is a class written for it (see {@link LogClass}), or a
     * proxy of the interface where such a class cannot be defined.
     */
    public static Object log(Object pageContext, Object classLoader) {
        ClassLoader loader = (ClassLoader) classLoader;
        try {
            Reflection r = REFLECTION.computeIfAbsent(loader, Reflection::new);
            Log log = new Log(pageContext, r);
            if (r.generatedLog != null) {
                try {
                    Object generated = r.generatedLog.newInstance(log, pageContext);
                    log.source = (java.util.function.Supplier<?>) generated;
                    return generated;
                } catch (ReflectiveOperationException | RuntimeException e) {
                    // the proxy below does the same, only slower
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

    /** The class for the execution log, or null: nothing about it may stop the agent from recording (a proxy does the same). */
    private static java.lang.reflect.Constructor<?> generatedLog(Class<?> executionLog, Method currentPageSource) {
        try {
            return LogClass.define(executionLog, currentPageSource);
        } catch (Throwable t) { // also a LinkageError for the class writer itself
            return null;
        }
    }

    private static final int MAX_LOOKUPS = 3;

    private static final class Reflection {
        final Class<?> executionLog;
        final Class<?> pageBase;
        final Method currentPageSource;
        final Method displayPath;
        final Method loadPage;
        final Class<?> pageContextClass;
        /** The constructor of the class that implements the execution log, or null when it could not be defined */
        final java.lang.reflect.Constructor<?> generatedLog;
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
                pageContextClass = loader.loadClass("lucee.runtime.PageContext");
                loadPage = loader.loadClass("lucee.runtime.PageSource").getMethod("loadPage", pageContextClass, boolean.class);
                generatedLog = generatedLog(executionLog, currentPageSource);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static final class Log implements InvocationHandler, java.util.function.ObjIntConsumer<String> {
        private final Object pageContext;
        private final Reflection r;
        /** The template that is current in the page context, asked of the generated class (a call); null with a proxy, which asks by reflection */
        java.util.function.Supplier<?> source;

        Log(Object pageContext, Reflection r) {
            this.pageContext = pageContext;
            this.r = r;
        }

        /**
         * The counters this request found recently, by statement: a loop runs the same few statements again and again, and each of
         * them would otherwise cost two map reads in the capture's state. One request is one thread's work (a page context is not shared),
         * so there is nothing to lock. An entry belongs to the capture (state) it was found in: a new capture makes it a miss.
         */
        private static final int RECENT = 128;
        private final Recent[] recent = new Recent[RECENT];

        private static final class Recent {
            final Recorder.State state;
            final Object source;
            final String id;
            final int position;
            final LongAdder counter;

            Recent(Recorder.State state, Object source, String id, int position, LongAdder counter) {
                this.state = state;
                this.source = source;
                this.id = id;
                this.position = position;
                this.counter = counter;
            }
        }

        /** What the generated execution log calls for every statement. */
        @Override
        public void accept(String id, int position) {
            try {
                record(id, position);
            } catch (Throwable t) {
                // Losing a hit is better than failing the request being measured.
            }
        }

        private void record(String id, int position) throws Exception {
            if (!Recorder.active) {
                return;
            }
            Object source = this.source != null ? this.source.get() : r.currentPageSource.invoke(pageContext);
            if (source == null) {
                return;
            }
            Recorder.State state = Recorder.state();
            int slot = id == null ? 0 : (id.hashCode() * 31 + position) & (RECENT - 1);
            Recent known = recent[slot];
            if (known != null && known.state == state && known.position == position && known.source == source
                && (known.id == id || (id != null && id.equals(known.id)))) {
                known.counter.increment();
                return;
            }
            LongAdder counter = state.site(source, id, position);
            if (counter != null) {
                if (id != null && !state.isOverflow(counter)) {
                    recent[slot] = new Recent(state, source, id, position, counter);
                }
                counter.increment();
                return;
            }
            resolve(state, source, position, id);
        }

        /**
         * The first hit of a statement (per current template): works out where it is recorded, remembers it, and records it.
         * The class that called exeLogStart is the compiled page of the file holding the statement. It differs from the
         * current template's page when a closure runs on behalf of another file: only then is the statement recorded by
         * class (the path would be the caller's). Everything else stays recorded by path, as before.
         */
        private void resolve(Recorder.State state, Object source, int position, String id) throws Exception {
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
                    accept((String) args[1], (Integer) args[0]);
                    return null;
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == args[0];
                case "toString":
                    return "lucee-coverage agent execution log";
                default:
                    return null; // init, end, release
            }
        }
    }
}
