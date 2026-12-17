package io.github.xdecock.luceecoverage;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.LongAdder;

import lucee.runtime.Page;
import lucee.runtime.PageContext;
import lucee.runtime.PageSource;
import lucee.runtime.engine.ExecutionLog;

/**
 * Lucee ExecutionLog that counts, per template, how many times each source offset was executed.
 * Lucee calls start(offset, id) for every statement it runs while an execution log is configured.
 */
public class LineRecorder implements ExecutionLog {

    /** Weak: a page source Lucee drops (a recompiled page) must not be kept alive by what is remembered about it. */
    private static final Map<PageSource, String> PATHS = Collections.synchronizedMap(new WeakHashMap<>());

    private static final Map<PageSource, Class<?>> PAGE_CLASSES = Collections.synchronizedMap(new WeakHashMap<>());

    /** Failed lookups of a page's class; after {@link #MAX_LOOKUPS} the statement is recorded by path and remembered. */
    private static final Map<PageSource, Integer> FAILED_LOOKUPS = Collections.synchronizedMap(new WeakHashMap<>());
    private static final int MAX_LOOKUPS = 3;
    private static final StackWalker PAGE_WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private PageContext pc;

    @Override
    public void init(PageContext pc, Map<String, String> arguments) {
        this.pc = pc;
    }

    @Override
    public void release() {
    }

    @Override
    public void start(int position, String id) {
        if (!Recorder.active) {
            return;
        }
        try {
            PageSource source = pc.getCurrentTemplatePageSource();
            if (source == null) {
                return;
            }
            Recorder.State state = Recorder.state();
            LongAdder counter = state.site(source, id, position);
            if (counter != null) {
                counter.increment();
                return;
            }
            resolve(state, source, position, id);
        } catch (Throwable t) {
            // Losing a hit is better than failing the request being measured (the agent's log does the same).
        }
    }

    /**
     * The first hit of a statement (per current template): works out where it is recorded, remembers it, and records it.
     * The class that called exeLogStart is the compiled page of the file holding the statement. It differs from the
     * current template's page when a closure runs on behalf of another file: only then is the statement recorded by
     * class (the path would be the caller's). Everything else stays recorded by path, as before.
     */
    private void resolve(Recorder.State state, PageSource source, int position, String id) {
        Class<?> page = PAGE_WALKER.walk(frames -> frames.map(StackWalker.StackFrame::getDeclaringClass)
            .filter(Page.class::isAssignableFrom).findFirst()).orElse(null);
        boolean known = true;
        if (page != null) {
            Class<?> current = PAGE_CLASSES.get(source);
            if (current == null) {
                try {
                    Page loaded = source.loadPage(pc, false);
                    if (loaded != null) {
                        current = loaded.getClass();
                        PAGE_CLASSES.put(source, current);
                    }
                } catch (Exception e) {
                    // Not remembered: this hit is recorded by path below and the next one tries again, a few times.
                    FAILED_LOOKUPS.merge(source, 1, Integer::sum);
                }
            }
            if (current != null && current != page) {
                LongAdder counter = state.counter(page, position);
                state.cache(source, id, position, counter);
                counter.increment();
                return;
            }
            known = current != null || FAILED_LOOKUPS.getOrDefault(source, 0) >= MAX_LOOKUPS;
        }
        LongAdder counter = state.counter(PATHS.computeIfAbsent(source, s -> Recorder.canonical(s.getDisplayPath())), position);
        if (known) {
            state.cache(source, id, position, counter);
        }
        counter.increment();
    }

    @Override
    public void end(int position, String id) {
    }
}
