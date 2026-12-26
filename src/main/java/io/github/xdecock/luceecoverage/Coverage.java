package io.github.xdecock.luceecoverage;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.LongAdder;

import io.github.xdecock.luceecoverage.analysis.EngineCharset;
import io.github.xdecock.luceecoverage.analysis.SourceText;

/** Entry point for the CFML side: createObject("java", "io.github.xdecock.luceecoverage.Coverage"). */
public final class Coverage {

    private Coverage() {
    }

    private static final java.util.concurrent.atomic.AtomicLong CAPTURES = new java.util.concurrent.atomic.AtomicLong();

    /**
     * Which capture this is: it changes each time {@link #start()} clears what was recorded, so a caller that keeps something derived
     * from a capture (an analysis of its files) can tell that it belongs to an earlier one.
     */
    public static long captureId() {
        return CAPTURES.get();
    }

    private static final java.util.concurrent.atomic.AtomicLong RECOMPILES = new java.util.concurrent.atomic.AtomicLong();

    /** Changes with each recompile(), which drops figures: what was derived from them, by whichever caller, is out of date. */
    public static long recompileCount() {
        return RECOMPILES.get();
    }

    static void recompiled() {
        RECOMPILES.incrementAndGet();
    }

    /** Clears what was recorded and starts recording. */
    public static void start() {
        CAPTURES.incrementAndGet();
        java.util.List<Requests.Request> earlier;
        Requests.lockReset(); // no request folds into the old capture's jump tables once they are cleared
        try {
            Recorder.reset(); // first: a request made meanwhile must not be kept with the capture that is going away
            earlier = Requests.reset();
            try {
                io.github.xdecock.luceecoverage.agent.Probes.reset();
            } catch (NoClassDefFoundError e) {
                // the bundle mode has no agent
            }
        } finally {
            Requests.unlockReset();
        }
        Requests.forgetReports(earlier); // first: a thread retired next must not merge into a report nothing can read
        Requests.retireThreads(); // a thread of the earlier capture that outlived its request records into this one
        Recorder.active = true;
    }

    /**
     * The conditional jumps of a page, with how often each fell through and was taken (the agent started with the
     * {@code expressions} argument counts them): maps with line, method, opcode, fall and taken, in code order.
     */
    public static java.util.List<Map<String, Object>> jumps(Class<?> pageClass) {
        try {
            return io.github.xdecock.luceecoverage.agent.Probes.jumps(pageClass);
        } catch (NoClassDefFoundError e) {
            return java.util.Collections.emptyList(); // the bundle mode has no agent, so nothing counts jumps
        }
    }

    /** Whether the agent tried to count the jumps of the page and could not: they are then missing, not absent (reason {@code not-probed}). */
    public static boolean jumpsNotProbed(Class<?> pageClass) {
        try {
            return io.github.xdecock.luceecoverage.agent.Probes.notProbed(pageClass);
        } catch (NoClassDefFoundError e) {
            return false; // the bundle mode has no agent
        }
    }

    /** The lines of the defaults of arguments of the classes that the agent could not probe: not logged, so not in any figure. */
    private static List<Integer> defaultsNotLogged(List<Class<?>> pageClasses) {
        java.util.SortedSet<Integer> lines = new java.util.TreeSet<>();
        try {
            for (Class<?> pageClass : pageClasses) {
                for (int line : io.github.xdecock.luceecoverage.agent.DefaultProbe.missedLines(pageClass)) {
                    lines.add(line);
                }
            }
        } catch (NoClassDefFoundError e) {
            // the bundle mode has no agent
        }
        return new java.util.ArrayList<>(lines);
    }

    /** Whether the agent counts the jumps of the pages (it was started with the {@code expressions} argument). */
    public static boolean countsJumps() {
        try {
            return io.github.xdecock.luceecoverage.agent.Probes.enabled();
        } catch (NoClassDefFoundError e) {
            return false; // the bundle mode has no agent
        }
    }

    /**
     * Whether the counts of the expression arms are exact when threads go through the same jump at the same time: true for the agent that counts
     * jumps (each thread counts in a set of its own), false where nothing counts them (the bundle, an agent without {@code expressions}).
     */
    public static boolean exactCounts() {
        return countsJumps();
    }

    /** The build version of lucee-coverage (the version the release or the local build was given), "unknown" when the jar carries none. */
    public static String version() {
        try (java.io.InputStream in = Coverage.class.getResourceAsStream("/lucee-coverage-version.properties")) {
            if (in != null) {
                java.util.Properties p = new java.util.Properties();
                p.load(in);
                String v = p.getProperty("version");
                if (v != null && !v.trim().isEmpty() && !v.contains("${")) return v.trim();
            }
        } catch (java.io.IOException e) {
            // unknown
        }
        return "unknown";
    }

    /**
     * Why {@link #countsJumps()} is false, as a fixed word: "" when it is true, "agent-not-started-with-expressions" for the agent without
     * its {@code expressions} argument, "bundle-mode" for the bundle (it has no agent classes, so no jump probes).
     */
    public static String expressionsReason() {
        try {
            return io.github.xdecock.luceecoverage.agent.Probes.enabled() ? "" : "agent-not-started-with-expressions";
        } catch (NoClassDefFoundError e) {
            return "bundle-mode";
        }
    }

    /**
     * Whether this agent logs the statements of a component outside its functions (the pseudo-constructor: {@code this.x = 1},
     * {@code variables.x = 1}, {@code property}, an {@code if} or a tag {@code cfset} in a {@code cfcomponent}): false for the bundle, for an
     * agent started with {@code pseudoconstructor=off} and when the agent left Lucee's compiler as it was because it is not the one the rewrite
     * knows. Informational: the lines of such a component are in {@code lines()} only when it is true. Before the first page is compiled it
     * is the agent's intention.
     */
    public static boolean pseudoConstructorLogged() {
        try {
            return io.github.xdecock.luceecoverage.agent.Transformer.pseudoConstructorLogged();
        } catch (NoClassDefFoundError e) {
            return false;
        }
    }

    /**
     * Whether this agent's fresh-labels rewrite is in effect (see the agent's {@code freshlabels} option): false for the bundle, for an agent
     * started with {@code freshlabels=off} and once one of the Lucee classes it rewrites was refused. Before Lucee loads those classes (at its
     * first page compile) it is the agent's intention. Internal: it feeds the quirk {@code log-compile-failure}, which is left out while it is true.
     */
    public static boolean freshLabelsActive() {
        try {
            return io.github.xdecock.luceecoverage.agent.Transformer.freshLabelsActive();
        } catch (NoClassDefFoundError e) {
            return false;
        }
    }

    /**
     * Stops recording. The requests that are still running keep what they counted in their own report, and it is folded into the global counters
     * now (a request is folded once: its end adds nothing more): the global report is complete as of this call except for a hit a running thread
     * was recording at that very moment, which it misses (never counts too much). {@link #requestsRunning()} says whether any request is still running.
     */
    public static void stop() {
        Recorder.active = false;
        Requests.foldRunning();
        try {
            io.github.xdecock.luceecoverage.agent.Probes.settle();
        } catch (NoClassDefFoundError e) {
            // the bundle mode has no agent
        }
    }

    // ---- per-request coverage (see Requests) ---------------------------------------------------------------------------------------

    /**
     * How many threads are still running after their request ended (a cfthread that is not joined, one that stays in the background). They are not
     * in {@link #requestsRunning()}: no request waits for them. A thread that was started and has not run a statement yet is in neither count: 0 says
     * that no report can still grow from a thread that has run.
     */
    public static int threadsRunning() {
        return Requests.threadsRunning();
    }

    /** The same for the threads of the request {@code id}: 0 for an unknown one. While above 0, its report may still grow. */
    public static int requestThreadsRunning(String id) {
        return Requests.view(id).threadsRunning();
    }

    /** Whether reads, global and of a request, add what those threads have counted so far (default true). See {@code threadsRunning()}. */
    public static void withThreads(boolean enabled) {
        Requests.withThreads(enabled);
    }

    public static boolean withThreads() {
        return Requests.withThreads();
    }

    /** Turns the automatic mode on or off: while on, every request (every page context that no request started) is a request of its own, with an id of its own ({@link #currentRequest()}). */
    public static void perRequestAuto(boolean on) {
        Requests.auto(on);
    }

    public static boolean perRequestAuto() {
        return Requests.auto();
    }

    /**
     * Whether a read of the global counters adds the requests still running to the folded ones (off by default: the global report is then the sum of
     * the requests that ended). On, a read is under a lock that a request's fold also takes, so a request counts once, folded or running; a request still
     * running can be counted low, never high.
     */
    public static void liveGlobalRead(boolean on) {
        Requests.liveRead(on);
    }

    public static boolean liveGlobalRead() {
        return Requests.liveRead();
    }

    /**
     * How many requests, and tasks of running requests, have not ended: while above 0, the global counters (without {@link #liveGlobalRead}) and the
     * reports of those requests are not final. Threads that outlived their request are not in it: {@link #threadsRunning()}.
     */
    public static int requestsRunning() {
        return Requests.running();
    }

    /**
     * Opens the request {@code id} on the page context's log: until {@link #endRequest} what the thread records is the request's, and is added to the
     * global counters when it ends. Call both on the thread of the request. The page context is {@code getPageContext()} of the caller.
     */
    public static void beginRequest(String id, Object pageContext) {
        Requests.begin(id, pageContext);
    }

    /** Same, for the page context of the log that last recorded on this thread. */
    public static void beginRequest(String id) {
        Requests.begin(id, null);
    }

    /** Ends the request: false for an id that is unknown (never begun, released, expired). Its report stays readable until {@link #releaseRequest}. */
    public static boolean endRequest(String id) {
        return Requests.end(id);
    }

    /** Frees the report of the request (a no-op for an unknown id). */
    public static void releaseRequest(String id) {
        Requests.release(id);
    }

    /** The id of the request the current thread records for, "" when it records globally. */
    public static String currentRequest() {
        return Requests.currentId();
    }

    /** The ids of the reports held (running and finished, unreleased), sorted. */
    public static java.util.List<String> requests() {
        return Requests.ids();
    }

    /** Whether the request is known and has not ended. */
    public static boolean requestRunning(String id) {
        return Requests.view(id).live();
    }

    /** A value that changes while the request (or a task of it) runs and not after: a caller can keep an analysis of a finished request. */
    public static String requestStamp(String id) {
        return Requests.view(id).stamp();
    }

    /** Hits the request could not record because its own budget was spent. */
    public static long droppedHits(String requestId) {
        return requestId == null || requestId.isEmpty() ? droppedHits() : Requests.view(requestId).dropped();
    }

    /** Whether the request ran a statement of the file (its page classes, its path). */
    public static boolean requestTouched(java.util.List<Class<?>> pageClasses, String path, String requestId) {
        return Requests.view(requestId).touched(pageClasses, Recorder.canonical(path));
    }

    /** The jumps of a page with the counts of one request. */
    public static java.util.List<Map<String, Object>> jumps(Class<?> pageClass, String requestId) {
        if (requestId == null || requestId.isEmpty()) {
            return jumps(pageClass);
        }
        try {
            return io.github.xdecock.luceecoverage.agent.Probes.jumps(pageClass, Requests.view(requestId));
        } catch (NoClassDefFoundError e) {
            return java.util.Collections.emptyList();
        }
    }

    /**
     * Sets how many distinct statements a capture records (0 = automatic, a share of the heap; at most {@link #maxEntriesCeiling()}). Past it, statements seen for the first time
     * are not recorded (see {@link #droppedHits()}); the ones already recorded keep counting. It can change while recording.
     * Also set by -Dlucee.coverage.maxEntries or LUCEE_COVERAGE_MAX_ENTRIES.
     */
    public static void setMaxEntries(int max) {
        Recorder.setMaxEntries(max);
    }

    /** The most {@link #setMaxEntries(int)} can be given in this JVM (a quarter of the heap): more is clamped to it, with a line on stderr. */
    public static int maxEntriesCeiling() {
        return Recorder.ceiling();
    }

    /** The budget in force, see {@link #setMaxEntries(int)}. */
    public static int maxEntries() {
        return Recorder.maxEntries();
    }

    /** How many statements the capture in progress has recorded. */
    public static long entries() {
        return Recorder.state().entries();
    }

    /**
     * The budget that was spent in the capture in progress, or 0 if none was: {@link #maxEntries()} may have been raised since, and the
     * warning must name the limit the statements were refused at.
     */
    public static int budgetSpent() {
        return Recorder.state().spentAt();
    }

    /**
     * Hits that were recorded and left out of the reports because the loaded page lists no statement at their offset: a file edited and
     * compiled again during the capture, or a statement shape the offset scanner does not know. Normally 0; above 0, read it as a warning.
     */
    public static long staleHits() {
        return Recorder.state().staleHits();
    }

    /** How many hits of this capture were lost because the budget was spent: above 0 the figures are short. */
    public static long droppedHits() {
        if (!Requests.addsRunning()) {
            return Recorder.state().dropped();
        }
        Requests.lockRead();
        try {
            return Recorder.state().dropped() + Requests.liveDropped();
        } finally {
            Requests.unlockRead();
        }
    }

    /** Same as {@link #lineHits(Class, String, int)} for an engine whose offsets need no correction. */
    public static Map<Integer, Long> lineHits(Class<?> pageClass, String path) throws Exception {
        return lineHits(pageClass, path, 0);
    }

    /**
     * Line number -> number of executions, for every executable line of a page: 0 for a line that never ran.
     *
     * @param pageClass   the compiled page, compiled while the execution log was on
     * @param path        the source file the page was compiled from
     * @param scriptShift how many characters too far the engine counts the offsets of a script component
     *                    (a .cfc without tags) or of a .cfs file: Lucee 6.0 and 6.1 count them from an internal "&lt;cfscript&gt;" wrapper, 10 characters
     *                    before the file. Tag components, templates and script blocks inside templates are exact.
     */
    public static Map<Integer, Long> lineHits(Class<?> pageClass, String path, int scriptShift) throws Exception {
        return pageHitsOf(java.util.Collections.singletonList(pageClass), path, scriptShift).getLines();
    }

    /**
     * What the recorder has for one source file, whichever page classes hold it, in one call that needs no page class: the lookup of the
     * pages (Lucee's mappings, as the calling request sees them) happens inside. A struct, {@code {offsets: {"<offset>": hits, ...}, lines: {"<line>": hits, ...}, crc32,
     * instrumented}}: one key per counted statement (0 when it did not run), the offset in 0-based UTF-16 units from the start of the file with
     * a byte order mark not counted (what {@code pageHitsOf(...).getOffsets()} says), {@code crc32} as {@link PageHits#getCrc32()} (CRC-32 of the
     * raw bytes, a BOM included, as they were when recorded), and {@code instrumented} false (with {@code offsets} empty) for a file with no statement the
     * log reports (an interface, an empty component) or whose page was compiled before the agent. The hits of every class that holds statements
     * of the file are added (one per mapping that reaches it; an inherited component's and a closure's statements sit on the page class of their
     * own file), as {@link #pageHitsOf} does.
     * A file that is not read as UTF-8 adds {@code charset}, and {@code charsetAssumed} when the engine could not say it.
     *
     * <p>Callable from CFML ({@code createObject("java", "io.github.xdecock.luceecoverage.Coverage").fileHits(path)}) in a request thread, with
     * or without a capture: it reads what {@link #start()} has recorded so far, still moving while the capture runs, and frozen after
     * {@link #stop()} until the next {@code start()}. Before any capture it answers with every statement at 0.
     *
     * @param path the file, absolute (a symbolic link or a {@code ..} is resolved as for {@code lines()}). It must be a regular file with an
     *        extension the engine runs as CFML, under the physical folder of a mapping of the request once resolved (a link that leads out of it
     *        is refused); within that, any readable file is read, so it is to be chosen by trusted code, not taken from request input
     * @throws RuntimeException of type {@code lucee.coverage.page} for CFML (a {@code PageError} for Java) when the path is not a regular file,
     *         not a CFML file, is under no mapping of the request, does not compile, or the call is not made from a Lucee request
     */
    public static Map<String, Object> fileHits(String path) {
        return PageFiles.fileHits(path);
    }

    /**
     * Makes the next request or compile of a file read it again, whatever Lucee's freshness check says (the equivalent of
     * {@code pagePoolClear()} for one page, and more: that one still trusts the compiled class kept on disk when the modification date is
     * unchanged): the page sources of the file in every mapping of the request are flushed, and what the recorder holds for the file (hits keyed
     * by its path and by its old page classes) is dropped, so that {@link #fileHits(String)} then shows the new compilation only. Hits of a
     * request still running on the old page when it is called may be lost or may land on the new compilation.
     *
     * @param path the file: the rules of {@link #fileHits(String)} apply (a regular CFML file under a mapping, resolved; a file that no longer
     *        exists is accepted), and it is to be chosen by trusted code, not taken from request input
     * @return how many page sources were flushed
     * @throws RuntimeException of type {@code lucee.coverage.page} when the path is not a CFML file, is a directory, is under no mapping of the request or the call is not made
     *         from a Lucee request
     */
    public static int recompile(String path) {
        return PageFiles.recompile(path);
    }

    /** {@link #recompile(String)} for each path of a list or an array (CFML arrays are lists): the total of the page sources flushed. */
    public static int recompile(java.util.Collection<?> paths) {
        int flushed = 0;
        for (Object path : paths) {
            flushed += PageFiles.recompile(String.valueOf(path));
        }
        return flushed;
    }

    /** Whether this recorder offers {@link #fileHits(String)}: always, on any engine (the lookup is feature-tested per call). */
    public static boolean supportsFileHits() {
        return true;
    }

    /**
     * Whether {@link #recompile(String)} can work here: called from a Lucee request whose page sources have {@code flush()} (Lucee 5.3 to 8.0
     * all do). False outside a request, so ask it from a request (Coverage.cfc's capabilities() does).
     */
    public static boolean supportsRecompile() {
        return PageFiles.canFlush();
    }

    /** What a page recorded, as statements and as lines: both come from one read of the source file, the CRC-32 from the recording. */
    public static final class PageHits {
        private final Map<Integer, Long> offsets;
        private final Map<Integer, Long> lines;
        private final String crc32;
        private final boolean instrumented;
        private final List<Integer> defaultsNotLogged;
        private final String charset;
        private final boolean charsetAssumed;

        PageHits(Map<Integer, Long> offsets, Map<Integer, Long> lines, String crc32, boolean instrumented, List<Integer> defaultsNotLogged) {
            this(offsets, lines, crc32, instrumented, defaultsNotLogged, new EngineCharset.Reading(java.nio.charset.StandardCharsets.UTF_8, false));
        }

        PageHits(Map<Integer, Long> offsets, Map<Integer, Long> lines, String crc32, boolean instrumented, List<Integer> defaultsNotLogged, EngineCharset.Reading reading) {
            this.charset = reading.charset.equals(java.nio.charset.StandardCharsets.UTF_8) ? "" : reading.charset.name();
            this.charsetAssumed = reading.assumed;
            this.defaultsNotLogged = defaultsNotLogged;
            this.offsets = offsets;
            this.lines = lines;
            this.crc32 = crc32;
            this.instrumented = instrumented;
        }

        /**
         * Whether the page was compiled with the execution log on: its bytecode calls {@code exeLogStart}. A page compiled before the
         * agent, or loaded from Lucee's class cache, has no such call, so it has no executable line: that is not a file with nothing to
         * cover, and the caller must not read it as 0 of 0. But a page with no statement that Lucee logs reads the same way (an interface,
         * an empty component, a component with empty functions or pseudo-constructor statements only): {@code false} does not say which,
         * the source has to be parsed (Coverage.cfc does, and reports not-instrumented only for a page that has statements).
         */
        public boolean isInstrumented() {
            return instrumented;
        }

        /**
         * The lines of the arguments' defaults that are expressions and that the agent could not probe (the page class is too large with the
         * probe, or was compiled without the agent being told): they are in no other figure of this file, which is incomplete there.
         */
        public List<Integer> getDefaultsNotLogged() {
            return defaultsNotLogged;
        }

        /**
         * CRC-32 (8 hex digits) of the source these figures belong to, what offsets.json says: the bytes on disk when the capture first
         * recorded a statement of the file ("" when they could not be read then); for a file with nothing recorded, the bytes on disk now.
         * The offsets and lines are computed with the source on disk now, so they mean something only while the two are the same.
         */
        public String getCrc32() {
            return crc32;
        }

        /** The charset the source was read with when it is not UTF-8 (else empty): offsets count its characters. */
        public String getCharset() {
            return charset;
        }

        /** Whether the engine could not say the charset of the file, which was assumed: the lines of non-ASCII text may be off. */
        public boolean isCharsetAssumed() {
            return charsetAssumed;
        }

        /** Source offset of a statement -> executions, see {@link Coverage#offsetHits}. */
        public Map<Integer, Long> getOffsets() {
            return offsets;
        }

        /** Line number -> executions, see {@link Coverage#lineHits(Class, String, int)}. */
        public Map<Integer, Long> getLines() {
            return lines;
        }
    }

    /**
     * The offsets and the lines of one source file that Lucee compiled to several page classes (one per mapping that reaches the folder, a
     * file run through {@code /app} and read through {@code /lib}): the hits of every class are added, statement by statement. The
     * hits that were recorded by path, because their class was not known, are added once. A class that logs nothing (compiled before the
     * agent, say) is left out when another one logs. The classes that log must list the same statements of the file: if they do not,
     * they are not of one source and nothing is guessed, an {@link IllegalStateException} says so.
     *
     * @param pageClasses the compiled pages of the file, at least one
     */
    public static PageHits pageHitsOf(java.util.List<Class<?>> pageClasses, String path, int scriptShift) throws Exception {
        return pageHitsOf(pageClasses, path, scriptShift, (String) null);
    }

    /** The same, from the counters of one request (same shapes, same keys), or the global ones when {@code requestId} is null or empty. */
    public static PageHits pageHitsOf(java.util.List<Class<?>> pageClasses, String path, int scriptShift, String requestId) throws Exception {
        return pageHitsOf(pageClasses, path, scriptShift, requestId == null || requestId.isEmpty() ? null : Requests.view(requestId));
    }

    /** The same, from the counters of a view (a request's, a scratch request's), or the global ones when it is null. */
    static PageHits pageHitsOf(java.util.List<Class<?>> pageClasses, String path, int scriptShift, Requests.View view) throws Exception {
        byte[] bytes = Files.readAllBytes(Paths.get(path));
        EngineCharset.Reading reading = EngineCharset.of(pageClasses.get(0), path, bytes);
        String source = SourceText.decode(bytes, reading.charset);
        // The figures belong to the source as it was when the capture first recorded a statement of the file, not to what is on disk now.
        final Recorder.State capture = view == null ? Recorder.state() : view.capture();
        String canonical = Recorder.canonical(path);
        String recorded = view == null ? null : view.source(canonical); // the request's own, which a recompile does not drop
        if (recorded == null && capture != null) {
            recorded = capture.source(canonical);
            // statements of one of these classes ran and their file could not be told: nothing says which source they are of
            if (recorded == null && pageClasses.stream().anyMatch(c -> "".equals(capture.classPath(c)))) {
                recorded = "";
            }
        }
        Measured page = measure(pageClasses, path, source, scriptShift, view);
        Map<Integer, Long> measured = page.offsets;
        // figures of a file whose source found no room to be noted: nothing says which source they are of
        boolean unnoted = recorded == null && capture != null && capture.sourcesRefused() && measured.values().stream().anyMatch(hits -> hits > 0);
        String crc32 = recorded != null ? recorded : unnoted ? "" : Recorder.crc32(bytes);
        int[] lineStarts = lineStarts(source);
        TreeMap<Integer, Long> lines = new TreeMap<>();
        measured.forEach((offset, hits) -> lines.merge(lineOf(lineStarts, offset), hits, Long::sum));
        return new PageHits(measured, lines, crc32, page.instrumented, defaultsNotLogged(pageClasses), reading);
    }

    /**
     * Source offset -> number of executions, for every statement Lucee can report for a page: 0 for a statement that never ran.
     * The offsets are the ones of the source file: the script-component shift is already removed, so they can be
     * compared with the offsets of a parse of the same file (a statement's position in the AST). The text between two tags
     * that is only whitespace (a newline, a space) is a statement for Lucee, not one of the page's code: it is left out. A text with
     * something to read (a line of HTML) is at the offset of its first visible character.
     *
     * @param pageClass   the compiled page, compiled while the execution log was on
     * @param path        the source file the page was compiled from
     * @param scriptShift see {@link #lineHits(Class, String, int)}
     */
    public static Map<Integer, Long> offsetHits(Class<?> pageClass, String path, int scriptShift) throws Exception {
        return measure(java.util.Collections.singletonList(pageClass), path, read(pageClass, path), scriptShift, null).offsets;
    }

    /** The offsets of a page with their hits, and whether the page logs anything at all (see {@link PageHits#isInstrumented()}). */
    private static final class Measured {
        final Map<Integer, Long> offsets;
        final boolean instrumented;

        Measured(Map<Integer, Long> offsets, boolean instrumented) {
            this.offsets = offsets;
            this.instrumented = instrumented;
        }
    }

    private static Measured measure(java.util.List<Class<?>> pageClasses, String path, String source, int scriptShift, Requests.View view) throws Exception {
        int shift = isScriptComponent(path, source) ? scriptShift : 0;
        ExecutableLines.Statements statements = null;
        java.util.List<Class<?>> logging = new java.util.ArrayList<>();
        for (Class<?> pageClass : pageClasses) {
            ExecutableLines.Statements one = ExecutableLines.statements(pageClass);
            if (one.offsets().isEmpty() && pageClasses.size() > 1) {
                continue; // logs nothing: no hit to add, and not a reason to refuse the others
            }
            if (statements == null) {
                statements = one;
            } else if (!statements.offsets().equals(one.offsets()) || !statements.texts().equals(one.texts())) {
                throw new IllegalStateException("the page classes of " + path + " do not list the same statements ("
                        + statements.offsets().size() + " and " + one.offsets().size() + "): they were not compiled from one source");
            }
            logging.add(pageClass);
        }
        if (statements == null) {
            statements = ExecutableLines.statements(pageClasses.get(0));
            logging.add(pageClasses.get(0));
        }
        Set<Integer> executable = statements.offsets();
        // A literal text starts where the tag before it ends: its first character is usually a newline, on the line of that tag.
        // Only whitespace: not code, left out. Otherwise (a line of HTML) it is reported where its first visible character is.
        Set<Integer> blank = new HashSet<>();
        Map<Integer, Integer> visibleAt = new HashMap<>();
        statements.texts().forEach((offset, text) -> {
            int visible = 0;
            while (visible < text.length() && Character.isWhitespace(text.charAt(visible))) {
                visible++;
            }
            if (visible == text.length()) {
                if (!isConstantExpression(source, offset - shift)) {
                    blank.add(offset);
                }
            } else if (visible > 0) {
                // The literal is not the source character for character (Lucee drops comments and merges what is around them) and its offset
                // can be one late (a text that runs into a #): look for its first visible character instead of counting up to it.
                int lineEnds = SourceText.lineEnds(text, visible);
                int at = SourceText.firstVisible(source, offset - shift, lineEnds);
                if (at >= 0 && source.startsWith(SourceText.FENCE, at) && !text.startsWith(SourceText.FENCE, visible)) {
                    // A fence the literal does not hold: the text starts in a later tag island (Lucee 6).
                    at = SourceText.firstVisibleAcrossIslands(source, offset - shift, lineEnds);
                }
                if (at >= 0 && source.charAt(at) == text.charAt(visible)) {
                    visibleAt.put(offset, at + shift);
                }
            }
        });
        Map<Integer, Long> recorded = recordedHits(logging, path, executable, view);
        TreeMap<Integer, Long> offsets = new TreeMap<>();
        for (int offset : executable) {
            if (!blank.contains(offset) && offset >= shift) {
                offsets.putIfAbsent(visibleAt.getOrDefault(offset, offset) - shift, 0L);
            }
        }
        recorded.forEach((offset, hits) -> {
            if (!blank.contains(offset) && offset >= shift) {
                offsets.merge(visibleAt.getOrDefault(offset, offset) - shift, hits, Long::sum);
            }
        });
        return new Measured(offsets, !executable.isEmpty());
    }

    private static String read(Class<?> pageClass, String path) throws Exception {
        return EngineCharset.read(pageClass, path);
    }

    /**
     * What the recorder saw for one page, offsets as Lucee reports them. Hits are keyed by the compiled page class (the page
     * of the file that holds the statement, also for a closure run on behalf of another file); the path-keyed map holds the
     * statements whose page class could not be found.
     */
    private static Map<Integer, Long> recordedHits(java.util.List<Class<?>> pageClasses, String path, Set<Integer> executable, Requests.View view) {
        // Global read that also counts the requests still running: under the lock a fold takes, so a request is either folded or running here.
        boolean live = view == null && Requests.addsRunning();
        if (live) {
            Requests.lockRead();
        }
        try {
            return recordedHitsOf(pageClasses, path, executable, view, live);
        } finally {
            if (live) {
                Requests.unlockRead();
            }
        }
    }

    private static Map<Integer, Long> recordedHitsOf(java.util.List<Class<?>> pageClasses, String path, Set<Integer> executable, Requests.View view, boolean live) {
        Map<Integer, Long> out = new TreeMap<>();
        for (Class<?> pageClass : pageClasses) {
            if (view != null) {
                view.byPage(pageClass).forEach((offset, hits) -> out.merge(offset, hits, Long::sum));
                continue;
            }
            Map<Integer, LongAdder> byPage = Recorder.hitsOf(pageClass);
            if (byPage != null) {
                byPage.forEach((offset, hits) -> out.merge(offset, hits.sum(), Long::sum));
            }
            if (live) {
                Requests.liveByPage(pageClass).forEach((offset, hits) -> out.merge(offset, hits, Long::sum));
            }
        }
        String canonical = Recorder.canonical(path);
        Map<Integer, Long> byPath = new TreeMap<>();
        if (view != null) {
            byPath.putAll(view.byPath(canonical));
        } else {
            Map<Integer, LongAdder> global = Recorder.hitsOf(canonical);
            if (global != null) {
                global.forEach((offset, hits) -> byPath.put(offset, hits.sum()));
            }
            if (live) {
                Requests.liveByPath(canonical).forEach((offset, hits) -> byPath.merge(offset, hits, Long::sum));
            }
        }
        if (!byPath.isEmpty()) {
            // A path outlives the compilations of its file (an edit, a mutant written over it): an offset the page does not list is a
            // statement of an earlier one. Hits keyed by the page class cannot be, so they are not filtered.
            long[] left = {0};
            byPath.forEach((offset, hits) -> {
                if (executable.contains(offset)) {
                    out.merge(offset, hits, Long::sum);
                } else {
                    left[0] += hits;
                }
            });
            // Never silent: it is an earlier compilation, or a statement this tool does not know how to list (see staleHits()).
            if (view == null) {
                Recorder.state().stale(canonical, left[0]);
            }
        }
        return out;
    }

    /**
     * Whether what is compiled at this offset is a constant written through {@code #...#} and not the text between two tags: Lucee logs such a statement
     * after the {@code #}, where a quote or a parenthesis comes first, blanks aside. A text of the source can have neither there without holding it.
     */
    private static boolean isConstantExpression(String source, int at) {
        int i = Math.max(at, 0);
        while (i < source.length() && Character.isWhitespace(source.charAt(i))) {
            i++;
        }
        return i < source.length() && "\"'(".indexOf(source.charAt(i)) >= 0;
    }

    /**
     * A file written in script, whose offsets Lucee 6.0 and 6.1 count from an internal wrapper: a {@code .cfs} file, and a component written
     * in script, one whose first significant character is not the start of a tag. Whitespace and comments before it
     * do not count (a docblock, a {@code <!--- --->} comment), and what the file says further down does not matter: a script
     * component may well mention {@code <cfcomponent>} in a string or a comment.
     */
    public static boolean isScriptComponent(String path, String source) {
        String name = path.toLowerCase();
        return name.endsWith(".cfs") || (name.endsWith(".cfc") && firstSignificant(source) != '<');
    }

    /** The first character that is neither whitespace nor part of a comment, or 0 when there is none. */
    private static char firstSignificant(String source) {
        int i = source.startsWith("\uFEFF") ? 1 : 0;
        int n = source.length();
        while (i < n) {
            char c = source.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (source.startsWith("/*", i)) {
                int end = source.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
            } else if (source.startsWith("//", i)) {
                // a line ends at a line feed, a carriage return or both: a file with old Mac line ends is one
                i += 2;
                while (i < n && source.charAt(i) != '\n' && source.charAt(i) != '\r') {
                    i++;
                }
            } else if (source.startsWith("<!---", i)) {
                i = SourceText.endOfCfmlComment(source, i);
            } else {
                return c;
            }
        }
        return 0;
    }

    private static int lineOf(int[] lineStarts, int offset) {
        int index = Arrays.binarySearch(lineStarts, offset);
        return (index >= 0 ? index : -index - 2) + 1;
    }

    private static int[] lineStarts(String source) {
        int lines = 1;
        for (int i = 0; i < source.length(); i++) {
            if (SourceText.isLineEnd(source, i)) {
                lines++;
            }
        }
        int[] starts = new int[lines]; // one entry a line, not one a character
        int n = 0;
        starts[n++] = 0;
        for (int i = 0; i < source.length(); i++) {
            if (SourceText.isLineEnd(source, i)) {
                starts[n++] = i + 1;
            }
        }
        return starts;
    }
}
