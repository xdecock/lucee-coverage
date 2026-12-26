package io.github.xdecock.luceecoverage;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Lucee ExecutionLog that counts, per template, how many times each source offset was executed.
 * Lucee calls start(offset, id) for every statement it runs while an execution log is configured.
 *
 * <p>This class is version-agnostic: it supports Lucee 5.3 through 8.0+ by delegating
 * PageSource operations to a {@link PageSourceAdapter} that is selected at runtime based on
 * the detected Lucee version.
 *
 * <p>NOTE: This class implements our own ExecutionLog interface (a stub compatible with
 * lucee.runtime.engine.ExecutionLog from Lucee 5-7). The stub interface allows us to compile
 * against Lucee 8.0.0.310 (which doesn't have ExecutionLog), while still implementing the
 * methods needed by Lucee 5-7. At runtime on Lucee 5-7, instanceof checks and OSGi loading
 * will treat our stub-implementing class as compatible with Lucee's ExecutionLog because they
 * have identical method signatures.
 */
public class LineRecorder extends StatementLog implements ExecutionLog {

    /** Weak: a page source Lucee drops (a recompiled page) must not be kept alive by what is remembered about it. */
    private static final Map<Object, String> PATHS = Collections.synchronizedMap(new WeakHashMap<>());

    private static final Map<Object, Class<?>> PAGE_CLASSES = Collections.synchronizedMap(new WeakHashMap<>());

    /** Failed lookups of a page's class; after {@link #MAX_LOOKUPS} the statement is recorded by path and remembered. */
    private static final Map<Object, Integer> FAILED_LOOKUPS = Collections.synchronizedMap(new WeakHashMap<>());
    private static final int MAX_LOOKUPS = 3;

    private static final PageSourceAdapter PAGE_SOURCE_ADAPTER = PageSourceAdapter.create();
    private static final Class<?> PAGE_CLASS;
    static {
        try {
            PAGE_CLASS = Class.forName("lucee.runtime.Page");
        } catch (ClassNotFoundException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private Object pc;

    public void init(Object pc, Map<String, String> arguments) {
        this.pc = pc;
        origin = Requests.Origin.here(); // init() runs on the thread that makes the page context
    }

    public void release() {
        released();
    }

    /** What an event does is {@link StatementLog#hit} (the cache and the lookups): the agent's log ends in the same code. */
    public void start(int position, String id) {
        if (!Recorder.active && !Recorder.scratch) {
            return;
        }
        try {
            Object currentPageSource = getCurrentTemplatePageSource(pc);
            hit(currentPageSource, position, id);
        } catch (Throwable t) {
            // Losing a hit is better than failing the request being measured (the agent's log does the same).
        }
    }

    private static Object getCurrentTemplatePageSource(Object pc) throws Exception {
        // Reflection: pc.getCurrentTemplatePageSource()
        return pc.getClass().getMethod("getCurrentTemplatePageSource").invoke(pc);
    }

    @Override
    protected Object pageContext() {
        return pc;
    }

    @Override
    protected Class<?> pageBase() {
        return PAGE_CLASS;
    }

    @Override
    protected Class<?> loadedClass(Object source) {
        Class<?> current = PAGE_CLASSES.get(source);
        if (current == null) {
            try {
                Object loaded = PAGE_SOURCE_ADAPTER.loadPage(source, pc);
                if (loaded != null) {
                    current = loaded.getClass();
                    PAGE_CLASSES.put(source, current);
                }
            } catch (Exception e) {
                // Not remembered: this hit is recorded by path and the next one tries again, a few times.
                FAILED_LOOKUPS.merge(source, 1, Integer::sum);
            }
        }
        return current;
    }

    @Override
    protected boolean lookupsGivenUp(Object source) {
        return FAILED_LOOKUPS.getOrDefault(source, 0) >= MAX_LOOKUPS;
    }

    @Override
    protected String pathOf(Object source) {
        return PATHS.computeIfAbsent(source, s -> Recorder.canonical(PAGE_SOURCE_ADAPTER.getDisplayPath(s)));
    }

    public void end(int position, String id) {
    }
}
