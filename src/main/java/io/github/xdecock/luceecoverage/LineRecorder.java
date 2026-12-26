package io.github.xdecock.luceecoverage;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import lucee.runtime.Page;
import lucee.runtime.PageContext;
import lucee.runtime.PageSource;
import lucee.runtime.engine.ExecutionLog;

/**
 * Lucee ExecutionLog that counts, per template, how many times each source offset was executed.
 * Lucee calls start(offset, id) for every statement it runs while an execution log is configured.
 */
public class LineRecorder extends StatementLog implements ExecutionLog {

    /** Weak: a page source Lucee drops (a recompiled page) must not be kept alive by what is remembered about it. */
    private static final Map<PageSource, String> PATHS = Collections.synchronizedMap(new WeakHashMap<>());

    private static final Map<PageSource, Class<?>> PAGE_CLASSES = Collections.synchronizedMap(new WeakHashMap<>());

    /** Failed lookups of a page's class; after {@link #MAX_LOOKUPS} the statement is recorded by path and remembered. */
    private static final Map<PageSource, Integer> FAILED_LOOKUPS = Collections.synchronizedMap(new WeakHashMap<>());
    private static final int MAX_LOOKUPS = 3;

    private PageContext pc;

    @Override
    public void init(PageContext pc, Map<String, String> arguments) {
        this.pc = pc;
        origin = Requests.Origin.here(); // init() runs on the thread that makes the page context
    }

    @Override
    public void release() {
        released();
    }

    /** What an event does is {@link StatementLog#hit} (the cache and the lookups): the agent's log ends in the same code. */
    @Override
    public void start(int position, String id) {
        if (!Recorder.active && !Recorder.scratch) {
            return;
        }
        try {
            hit(pc.getCurrentTemplatePageSource(), position, id);
        } catch (Throwable t) {
            // Losing a hit is better than failing the request being measured (the agent's log does the same).
        }
    }

    @Override
    protected Object pageContext() {
        return pc;
    }

    @Override
    protected Class<?> pageBase() {
        return Page.class;
    }

    @Override
    protected Class<?> loadedClass(Object source) {
        PageSource page = (PageSource) source;
        Class<?> current = PAGE_CLASSES.get(page);
        if (current == null) {
            try {
                Page loaded = page.loadPage(pc, false);
                if (loaded != null) {
                    current = loaded.getClass();
                    PAGE_CLASSES.put(page, current);
                }
            } catch (Exception e) {
                // Not remembered: this hit is recorded by path and the next one tries again, a few times.
                FAILED_LOOKUPS.merge(page, 1, Integer::sum);
            }
        }
        return current;
    }

    @Override
    protected boolean lookupsGivenUp(Object source) {
        return FAILED_LOOKUPS.getOrDefault((PageSource) source, 0) >= MAX_LOOKUPS;
    }

    @Override
    protected String pathOf(Object source) {
        return PATHS.computeIfAbsent((PageSource) source, s -> Recorder.canonical(s.getDisplayPath()));
    }

    @Override
    protected Object runningSource() {
        return pc.getCurrentPageSource();
    }

    @Override
    protected String virtualPathOf(Object source) {
        return ((PageSource) source).getRealpathWithVirtual();
    }

    @Override
    public void end(int position, String id) {
    }
}
