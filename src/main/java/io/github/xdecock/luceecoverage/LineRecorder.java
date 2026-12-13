package io.github.xdecock.luceecoverage;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import lucee.runtime.PageContext;
import lucee.runtime.PageSource;
import lucee.runtime.engine.ExecutionLog;

/**
 * Lucee ExecutionLog that counts, per template, how many times each source offset was executed.
 * Lucee calls start(offset, id) for every statement it runs while an execution log is configured.
 */
public class LineRecorder implements ExecutionLog {

    private static final Map<PageSource, String> PATHS = new ConcurrentHashMap<>();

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
        Recorder.record(PATHS.computeIfAbsent(source, s -> Recorder.canonical(s.getDisplayPath())), position);
    }

    @Override
    public void end(int position, String id) {
    }
}
