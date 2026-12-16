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
        Reflection r = REFLECTION.computeIfAbsent(loader, Reflection::new);
        return Proxy.newProxyInstance(loader, new Class<?>[] {r.executionLog}, new Log(pageContext, r));
    }

    private static final class Reflection {
        final Class<?> executionLog;
        final Class<?> pageBase;
        final Method currentPageSource;
        final Method displayPath;
        final Method loadPage;
        final Class<?> pageContextClass;
        final Map<Object, String> paths = new ConcurrentHashMap<>();
        /** page source -> class of its compiled page; only a class that was found is stored, a failed lookup is retried */
        final Map<Object, Class<?>> pageClasses = new ConcurrentHashMap<>();

        Reflection(ClassLoader loader) {
            try {
                executionLog = loader.loadClass("lucee.runtime.engine.ExecutionLog");
                pageBase = loader.loadClass("lucee.runtime.Page");
                currentPageSource = loader.loadClass("lucee.runtime.PageContext").getMethod("getCurrentTemplatePageSource");
                displayPath = loader.loadClass("lucee.runtime.PageSource").getMethod("getDisplayPath");
                pageContextClass = loader.loadClass("lucee.runtime.PageContext");
                loadPage = loader.loadClass("lucee.runtime.PageSource").getMethod("loadPage", pageContextClass, boolean.class);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static final class Log implements InvocationHandler {
        private final Object pageContext;
        private final Reflection r;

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
            LongAdder counter = Recorder.site(source, id);
            if (counter != null) {
                counter.increment();
                return;
            }
            resolve(source, (Integer) args[0], id);
        }

        /**
         * The first hit of a statement (per current template): works out where it is recorded, remembers it, and records it.
         * The class that called exeLogStart is the compiled page of the file holding the statement. It differs from the
         * current template's page when a closure runs on behalf of another file: only then is the statement recorded by
         * class (the path would be the caller's). Everything else stays recorded by path, as before.
         */
        private void resolve(Object source, int position, String id) throws Exception {
            int generation = Recorder.generation();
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
                        // Not remembered: this hit is recorded by path below and the next one tries again.
                    }
                }
                if (current != null && current != page) {
                    LongAdder counter = Recorder.counter(page, position);
                    Recorder.cache(source, id, counter, generation);
                    counter.increment();
                    return;
                }
                known = current != null;
            }
            String path = r.paths.get(source);
            if (path == null) {
                path = Recorder.canonical((String) r.displayPath.invoke(source));
                r.paths.put(source, path);
            }
            LongAdder counter = Recorder.counter(path, position);
            if (known) {
                Recorder.cache(source, id, counter, generation);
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
                default:
                    return null; // init, end, release
            }
        }
    }
}
