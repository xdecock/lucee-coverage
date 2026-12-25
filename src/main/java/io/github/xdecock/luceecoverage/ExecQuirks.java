package io.github.xdecock.luceecoverage;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Internal (feeds the conditional quirks of capabilities()): what the execution log of the running engine does with five constructs, found by running
 * {@code cfml/ExecProbeSubject.cfc} once in a scratch request ({@link Requests#scratch}: nothing it records reaches a capture) and reading
 * the lines it recorded. The reference of {@code cfml/ExecQuirks.cfc}: the same rule, the same words. No version number.
 *
 * <pre>
 * do-statement-logged         "true": the line of {@code do \{} has a statement of its own. "false": it has none.
 * default-arguments-unlogged  "true": the line of a literal default value alone on its line has none (the agent logs one with defaults=all, by default
 *                             it logs the expression ones only: the control line {@code default-expression} is in the evidence, not a word).
 * static-blocks-unlogged      "true": the statement inside {@code static \{ \}} has none.
 * try-finally-return          "true": the return of a try with a finally carries two conditional jumps (the ternary's and the compiler's abort
 *                             check), where one is the model's: only known where the jumps are counted (the agent with =expressions).
 * constant-output-merged      "true": of two constants on consecutive lines of a cfoutput ({@code ExecProbeTemplate.cfm}) the second has no statement:
 *                             the parser made one of them and of the text between.
 * </pre>
 * Each is "true", "false" or "unknown" (the probe did not run, its control lines were not recorded, the engine has no recorder here).
 */
public final class ExecQuirks {

    /** The words, in the order of the contract. */
    public static final String[] WORDS = {"do-statement-logged", "default-arguments-unlogged", "static-blocks-unlogged", "try-finally-return",
        "constant-output-merged"};

    /** The template half of the probe, next to the subject, which includes it. */
    static final String TEMPLATE = "ExecProbeTemplate.cfm";

    private static final Pattern MARK = Pattern.compile("// @([a-z-]+)\\s*$");

    private ExecQuirks() {
    }

    /** The marks of the subject: name -> line (1-based). */
    static Map<String, Integer> marks(String source) {
        Map<String, Integer> out = new LinkedHashMap<>();
        String[] lines = source.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            Matcher m = MARK.matcher(lines[i]);
            if (m.find()) {
                out.put(m.group(1), i + 1);
            }
        }
        return out;
    }

    /** Line (1-based) of a 0-based offset. */
    static int lineOf(String source, int offset) {
        int line = 1;
        for (int i = 0; i < offset && i < source.length(); i++) {
            if (source.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    /**
     * The rule, from what was recorded.
     *
     * @param source the text of the subject (the marks are read from it)
     * @param offsets statement offset (0-based, as {@code fileHits} says) -> hits: a key is a statement the log reports, 0 when it did not run
     * @param staticRan the static block was executed while the scratch request was open (the component was loaded inside it)
     * @param jumpLines the line of every conditional jump of the page, or null when the jumps are not counted here
     * @return word -> "true" | "false" | "unknown", and "evidence" (word -> text)
     */
    public static Map<String, Object> interpret(String source, Map<Integer, Long> offsets, boolean staticRan, List<Integer> jumpLines) {
        return interpret(source, offsets, staticRan, jumpLines, "", Map.of());
    }

    /**
     * The same, with what was recorded for the template of the probe.
     *
     * @param template the text of {@code ExecProbeTemplate.cfm}, empty when it was not read
     * @param templateOffsets its statement offsets, as {@code offsets}
     */
    public static Map<String, Object> interpret(String source, Map<Integer, Long> offsets, boolean staticRan, List<Integer> jumpLines, String template,
                                                Map<Integer, Long> templateOffsets) {
        Map<String, Integer> mark = marks(source);
        Map<Integer, Long> byLine = new TreeMap<>();
        offsets.forEach((offset, hits) -> byLine.merge(lineOf(source, offset), hits, Long::sum));
        Map<String, String> state = new LinkedHashMap<>();
        Map<String, String> evidence = new LinkedHashMap<>();
        for (String word : WORDS) {
            state.put(word, "unknown");
        }
        boolean doRan = ran(byLine, mark, "do-body");
        boolean defaultsRan = ran(byLine, mark, "default-body");
        boolean tryRan = ran(byLine, mark, "tf-return");
        if (!doRan) {
            evidence.put("do-statement-logged", "control line do-body not recorded: the probe did not run, or the log is off");
        } else {
            boolean logged = byLine.containsKey(mark.get("do-open"));
            state.put("do-statement-logged", String.valueOf(logged));
            evidence.put("do-statement-logged", "do-open line " + mark.get("do-open") + (logged ? " has " : " has no ") + "statement");
        }
        if (!defaultsRan) {
            evidence.put("default-arguments-unlogged", "control line default-body not recorded");
        } else {
            boolean logged = byLine.containsKey(mark.get("default"));
            state.put("default-arguments-unlogged", String.valueOf(!logged));
            evidence.put("default-arguments-unlogged", "default line " + mark.get("default") + (logged ? " has " : " has no ") + "statement"
                + (mark.containsKey("default-expression") ? "; expression default line " + mark.get("default-expression")
                    + (byLine.containsKey(mark.get("default-expression")) ? " has " : " has no ") + "statement" : ""));
        }
        if (!staticRan || !doRan) {
            evidence.put("static-blocks-unlogged", !staticRan ? "the static block did not run inside the probe" : "control line do-body not recorded");
        } else {
            boolean logged = byLine.containsKey(mark.get("static"));
            state.put("static-blocks-unlogged", String.valueOf(!logged));
            evidence.put("static-blocks-unlogged", "static line " + mark.get("static") + (logged ? " has " : " has no ") + "statement");
        }
        if (jumpLines == null) {
            evidence.put("try-finally-return", "the jumps are not counted here (needs the agent started with =expressions)");
        } else if (!tryRan) {
            evidence.put("try-finally-return", "control line tf-return not recorded");
        } else {
            int n = 0;
            for (int line : jumpLines) {
                if (line == mark.get("tf-return")) {
                    n++;
                }
            }
            evidence.put("try-finally-return", n + " conditional jump(s) on line " + mark.get("tf-return"));
            if (n >= 1) {
                state.put("try-finally-return", String.valueOf(n >= 2));
            }
        }
        constantMerged(template, templateOffsets, state, evidence);
        Map<String, Object> out = new LinkedHashMap<>(state);
        out.put("evidence", evidence);
        out.put("lines", new TreeMap<>(byLine));
        return out;
    }

    /** The word of the template: the lines are found by the text of the second constant and of the control. */
    private static void constantMerged(String template, Map<Integer, Long> offsets, Map<String, String> state, Map<String, String> evidence) {
        int nextLine = 0;
        int controlLine = 0;
        String[] lines = template.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].contains("#\"fold-next\"#")) {
                nextLine = i + 1;
            }
            if (lines[i].contains("#probeControl#")) {
                controlLine = i + 1;
            }
        }
        Map<Integer, Long> byLine = new TreeMap<>();
        offsets.forEach((offset, hits) -> byLine.merge(lineOf(template, offset), hits, Long::sum));
        if (nextLine == 0 || byLine.getOrDefault(controlLine, 0L) == 0) {
            evidence.put("constant-output-merged", "control line of the template not recorded");
            return;
        }
        boolean own = byLine.containsKey(nextLine);
        state.put("constant-output-merged", String.valueOf(!own));
        evidence.put("constant-output-merged", "second constant, line " + nextLine + (own ? " has " : " has no ") + "statement");
    }

    private static boolean ran(Map<Integer, Long> byLine, Map<String, Integer> mark, String name) {
        Integer line = mark.get(name);
        return line != null && byLine.getOrDefault(line, 0L) > 0;
    }

    /** All unknown, with the reason: what an engine without a recorder, or a probe that could not run, answers. */
    public static Map<String, Object> unknown(String reason) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String word : WORDS) {
            out.put(word, "unknown");
        }
        out.put("reason", reason);
        return out;
    }

    // ---- running it -------------------------------------------------------------------------------------------------------------

    private static volatile Map<String, Object> cached;

    /** The answer found earlier in this JVM (per class loader of the recorder), or null: it is a fact of the engine, not of a capture. */
    public static Map<String, Object> cached() {
        return cached;
    }

    private static final java.util.concurrent.locks.ReentrantLock RUN = new java.util.concurrent.locks.ReentrantLock();

    /**
     * Takes the lock of the probe: one probe at a time in the JVM, so that a second first call waits and reads the answer of the first (it would
     * otherwise run the subject again, whose static block runs once per class, and keep a wrong static-blocks-unlogged). Release with {@link #unlock()}.
     *
     * @param millis how long to wait
     * @return false when the lock could not be taken in time (the caller then answers unknown)
     */
    public static boolean lock(long millis) {
        try {
            return RUN.tryLock(millis, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Releases {@link #lock(long)}. */
    public static void unlock() {
        if (RUN.isHeldByCurrentThread()) {
            RUN.unlock();
        }
    }

    /** Forgets the answer (for the tests and the measurements). */
    public static void forget() {
        cached = null;
    }

    /**
     * Opens the scratch request the subject runs in. Call from the request that will run it, and give the result to {@link #finish}.
     * Whatever the capture is doing (nothing yet, running, stopped and not read yet) is left as it is.
     *
     * @param pageContext {@code getPageContext()} of the caller
     */
    public static Requests.Scratch begin(Object pageContext) {
        return Requests.scratch(pageContext);
    }

    /**
     * Reads what the scratch request recorded for the subject, closes it, and keeps the answer.
     *
     * @param scratch what {@link #begin} gave
     * @param path the subject's file
     * @param staticRan the subject was loaded after {@link #begin}
     */
    public static Map<String, Object> finish(Requests.Scratch scratch, String path, boolean staticRan) {
        try {
            String canonical = Recorder.canonical(path);
            Object pc = PageFiles.pageContext();
            if (pc == null) {
                return unknown("not a Lucee request");
            }
            String source = new String(Files.readAllBytes(Paths.get(canonical)), StandardCharsets.UTF_8);
            List<Class<?>> classes = PageFiles.pageClasses(pc, canonical);
            Requests.View view = scratch.view();
            Coverage.PageHits hits = Coverage.pageHitsOf(classes, canonical, PageFiles.scriptShift(), view);
            if (!hits.isInstrumented()) {
                return remember(unknown("the subject has no logged statement (compiled before the agent, or left out of it)"), staticRan);
            }
            List<Integer> jumpLines = null;
            if (Coverage.countsJumps()) {
                jumpLines = new ArrayList<>();
                for (Class<?> pageClass : classes) {
                    for (Map<String, Object> jump : io.github.xdecock.luceecoverage.agent.Probes.jumps(pageClass, view)) {
                        jumpLines.add(((Number) jump.get("line")).intValue());
                    }
                }
            }
            // the template the subject includes; its pages may not be there (an older copy of cfml/): the word is then unknown
            String template = "";
            Map<Integer, Long> templateOffsets = Map.of();
            String other = Recorder.canonical(Paths.get(canonical).resolveSibling(TEMPLATE).toString());
            if (Files.isRegularFile(Paths.get(other))) {
                List<Class<?>> pages = PageFiles.pageClasses(pc, other);
                template = new String(Files.readAllBytes(Paths.get(other)), StandardCharsets.UTF_8);
                templateOffsets = Coverage.pageHitsOf(pages, other, PageFiles.scriptShift(), view).getOffsets();
            }
            return remember(interpret(source, hits.getOffsets(), staticRan, jumpLines, template, templateOffsets), staticRan);
        } catch (Exception | LinkageError e) {
            return unknown("the probe failed: " + e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage()).replace('\n', ' '));
        } finally {
            scratch.close();
        }
    }

    /**
     * Keeps the answer of a first run only: a repeated one (forced) cannot run the static block again, so it knows less than what is kept, and
     * capabilities() would read that.
     */
    static Map<String, Object> remember(Map<String, Object> found, boolean firstRun) {
        if (firstRun) {
            cached = found;
        }
        return found;
    }
}
