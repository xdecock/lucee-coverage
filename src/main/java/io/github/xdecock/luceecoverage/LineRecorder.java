package io.github.xdecock.luceecoverage;

import java.io.File;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

import lucee.runtime.PageContext;
import lucee.runtime.PageSource;
import lucee.runtime.engine.ExecutionLog;

/**
 * Lucee ExecutionLog that counts, per template, how many times each source offset was executed.
 * Lucee calls start(offset, id) for every statement it runs while an execution log is configured.
 */
public class LineRecorder implements ExecutionLog {

    /** canonical file path -> (char offset -> hits) */
    static final Map<String, Map<Integer, LongAdder>> HITS = new ConcurrentHashMap<>();
    private static final Map<PageSource, String> PATHS = new ConcurrentHashMap<>();

    /** Off until TestBox begins a capture, so the config can stay on without recording everything. */
    static volatile boolean active = false;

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
        if (!active) {
            return;
        }
        PageSource source = pc.getCurrentTemplatePageSource();
        if (source == null) {
            return;
        }
        String path = PATHS.computeIfAbsent(source, s -> canonical(s.getDisplayPath()));
        HITS.computeIfAbsent(path, p -> new ConcurrentHashMap<>())
            .computeIfAbsent(position, p -> new LongAdder())
            .increment();
    }

    @Override
    public void end(int position, String id) {
    }

    static String canonical(String path) {
        try {
            return new File(path).getCanonicalPath();
        } catch (Exception e) {
            return path;
        }
    }

    static void reset() {
        HITS.clear();
    }
}
