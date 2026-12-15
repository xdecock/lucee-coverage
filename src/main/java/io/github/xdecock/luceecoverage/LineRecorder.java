package io.github.xdecock.luceecoverage;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import lucee.runtime.Page;
import lucee.runtime.PageContext;
import lucee.runtime.PageSource;
import lucee.runtime.engine.ExecutionLog;

/**
 * Lucee ExecutionLog that counts, per template, how many times each source offset was executed.
 * Lucee calls start(offset, id) for every statement it runs while an execution log is configured.
 */
public class LineRecorder implements ExecutionLog {

    private static final Map<PageSource, String> PATHS = new ConcurrentHashMap<>();

    private static final Map<PageSource, Class<?>> PAGE_CLASSES = new ConcurrentHashMap<>();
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
        PageSource source = pc.getCurrentTemplatePageSource();
        if (source == null) {
            return;
        }
        // The class that called exeLogStart is the compiled page of the file holding the statement. It differs from the
        // current template's page when a closure runs on behalf of another file: only then is the statement recorded by
        // class (the path would be the caller's). Everything else stays recorded by path, as before.
        Class<?> page = PAGE_WALKER.walk(frames -> frames.map(StackWalker.StackFrame::getDeclaringClass)
            .filter(Page.class::isAssignableFrom).findFirst()).orElse(null);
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
                    // Not cached: this hit is recorded by path below and the next one tries again.
                }
            }
            if (current != null && current != page) {
                Recorder.record(page, position);
                return;
            }
        }
        Recorder.record(PATHS.computeIfAbsent(source, s -> Recorder.canonical(s.getDisplayPath())), position);
    }

    @Override
    public void end(int position, String id) {
    }
}
