package io.github.xdecock.luceecoverage;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.xdecock.luceecoverage.analysis.Ast;
import io.github.xdecock.luceecoverage.analysis.Branches;
import io.github.xdecock.luceecoverage.analysis.Decisions;
import io.github.xdecock.luceecoverage.analysis.AstQuirks;
import io.github.xdecock.luceecoverage.analysis.EngineProbe;
import io.github.xdecock.luceecoverage.analysis.Expressions;
import io.github.xdecock.luceecoverage.analysis.LegacyParser;
import io.github.xdecock.luceecoverage.analysis.LoggedStatements;
import io.github.xdecock.luceecoverage.analysis.StringExpressions;

/**
 * The branch analysis of a source file, in Java (Lucee 7.0.0.296 and later, which parses a source into an AST): the decisions of its
 * statements, the branches inside its expressions matched with the jumps the agent counts, and what could not be measured. On the engines
 * before (Lucee 5.3 to 7.0.0.295, no astFromPath) the sources are parsed with the engine's compiler ({@link LegacyParser}, {@link #compilerParse}):
 * the same analysis, from a tree built from the compiler's. It is a
 * port of cfml/Decisions.cfc, Branches.cfc, Expressions.cfc, Spans.cfc and StringExpressions.cfc, which stay the reference: the answers
 * have the same content as the ones Coverage.cfc builds from them (see docs/java-analysis.md).
 *
 * <p>No Lucee type is linked: the parse is fetched by reflection from the class loader of a Lucee class the caller hands in (the page
 * class, or any class of the engine), and copied into plain maps and lists ({@link Ast#convert}), which nothing keeps once the analysis
 * of the file is done. Everything given back is made of {@link Map}, {@link List}, {@link String}, numbers and booleans.
 */
public final class BranchAnalysis {

    private static final String AST_UTIL = "lucee.runtime.util.AstUtil";

    private BranchAnalysis() {
    }

    // ---- the parse ----

    private static Method astMethod(Class<?> hint) {
        List<ClassLoader> loaders = new ArrayList<>();
        if (hint != null && hint.getClassLoader() != null) {
            loaders.add(hint.getClassLoader());
        }
        if (Thread.currentThread().getContextClassLoader() != null) {
            loaders.add(Thread.currentThread().getContextClassLoader());
        }
        loaders.add(BranchAnalysis.class.getClassLoader());
        for (ClassLoader loader : loaders) {
            try {
                return Class.forName(AST_UTIL, true, loader).getMethod("astFromPath", Object.class);
            } catch (ClassNotFoundException | NoSuchMethodException | LinkageError e) {
                // the next one
            }
        }
        return null;
    }

    /**
     * Whether this engine can parse a source from Java: Lucee 7.0.0.296 or later through AstUtil.astFromPath, earlier engines (5.3 and later)
     * through their compiler, as the engines whose astFromPath tree has no positions do (see {@link #compilerParse}). The caller falls back to the CFML analysis when not.
     *
     * @param hint a class of the engine (a page class, or the page context's)
     */
    public static boolean available(Class<?> hint) {
        return astMethod(hint) != null || LegacyParser.available(hint);
    }

    /**
     * Whether the parse of this engine is the one of its compiler, not astFromPath (Lucee before 7.0.0.296, and the builds of 7.0.0.296 up
     * whose astFromPath has no usable positions: see {@link #probe}). The analysis is the same; the
     * tree is built from the compiler's ({@link LegacyTree}).
     */
    public static boolean compilerParse(Class<?> hint) {
        boolean hasAst = astMethod(hint) != null;
        return compilerParse(hasAst, hasAst && Boolean.TRUE.equals(probe(hint).get("positions")), LegacyParser.available(hint));
    }

    /**
     * The rule: the compiler's tree is used when the engine has no astFromPath, or when its astFromPath tree has no usable positions
     * (the probe says so: Lucee 7.0.0.296 to 7.0.1.50), provided the compiler can be reached. Public so that the CFML side and the tests state it once.
     */
    public static boolean compilerParse(boolean hasAstFromPath, boolean astPositions, boolean legacyAvailable) {
        return (!hasAstFromPath || !astPositions) && legacyAvailable;
    }

    private static final Map<ClassLoader, Map<String, Object>> PROBES = new java.util.WeakHashMap<>();

    /**
     * What the AST of this engine is like (see {@link EngineProbe}), found by parsing a tiny source of ours and kept for the engine: positions
     * (the analysis can use the tree), ternaryDuplicated (the ternary's alternate is its consequent: LDEV-5977) and, when the parse failed,
     * error. An engine without astFromPath has positions false (its tree comes from the compiler: {@link #compilerParse}).
     *
     * @param hint a class of the engine
     */
    public static Map<String, Object> probe(Class<?> hint) {
        ClassLoader key = hint == null ? null : hint.getClassLoader();
        synchronized (PROBES) {
            Map<String, Object> known = key == null ? null : PROBES.get(key);
            if (known != null) {
                return known;
            }
        }
        Map<String, Object> found = new LinkedHashMap<>();
        java.io.File file = null;
        try {
            if (astMethod(hint) == null) {
                found.put("positions", false);
                found.put("ternaryDuplicated", false);
                found.put("error", "no astFromPath");
            } else {
                file = java.io.File.createTempFile("lucee-coverage-probe", ".cfc");
                java.nio.file.Files.write(file.toPath(), EngineProbe.SOURCE.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                found.putAll(EngineProbe.inspect(astParse(hint, file.getPath())));
            }
        } catch (java.io.IOException | RuntimeException | StackOverflowError e) {
            found.clear();
            found.put("positions", false);
            found.put("ternaryDuplicated", false);
            found.put("error", message(e));
        } finally {
            if (file != null) {
                file.delete();
            }
        }
        if (key != null) {
            synchronized (PROBES) {
                PROBES.put(key, found);
            }
        }
        return found;
    }

    private static final Map<ClassLoader, Map<String, Object>> QUIRKS = new java.util.WeakHashMap<>();

    /**
     * Internal (feeds capabilities().astQuirks): which position quirks of the parse of this engine are present, found by parsing a
     * small source of ours with the parser the analysis uses (astFromPath, or the compiler's tree) and comparing it with its text: see
     * {@link io.github.xdecock.luceecoverage.analysis.AstQuirks}. Kept for the engine, like {@link #probe}: one parse per class loader.
     *
     * @param hint a class of the engine
     * @return q1 .. q7 ("true", "false", "unknown"), parts, evidence, parser ("astFromPath" or "compiler"), error (only when the parse failed)
     */
    public static Map<String, Object> astQuirks(Class<?> hint) {
        ClassLoader key = hint == null ? null : hint.getClassLoader();
        synchronized (QUIRKS) {
            Map<String, Object> known = key == null ? null : QUIRKS.get(key);
            if (known != null) {
                return known;
            }
        }
        // concurrent first calls: one parses, the others wait for its answer (two parses at once would only repeat the work, on the engine's own compiler)
        synchronized (QUIRKS_RUN) {
            synchronized (QUIRKS) {
                Map<String, Object> known = key == null ? null : QUIRKS.get(key);
                if (known != null) {
                    return known;
                }
            }
            return findAstQuirks(hint, key);
        }
    }

    private static final Object QUIRKS_RUN = new Object();

    private static Map<String, Object> findAstQuirks(Class<?> hint, ClassLoader key) {
        String parser = "none";
        Object tree = null;
        String error = null;
        java.io.File file = null;
        try {
            if (!available(hint)) {
                error = "no parser";
            } else {
                parser = compilerParse(hint) ? "compiler" : "astFromPath";
                file = java.io.File.createTempFile("lucee-coverage-quirks", ".cfc");
                java.nio.file.Files.write(file.toPath(), AstQuirks.SOURCE.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                tree = parse(hint, file.getPath());
            }
        } catch (java.io.IOException | RuntimeException | StackOverflowError e) {
            error = message(e);
        } finally {
            if (file != null) {
                file.delete();
            }
        }
        Map<String, Object> found = new LinkedHashMap<>();
        try {
            found.putAll(AstQuirks.inspect(tree, AstQuirks.SOURCE, error));
        } catch (RuntimeException | StackOverflowError e) { // a tree of a shape the probe does not expect: unknown, never an exception
            found.putAll(AstQuirks.inspect(null, AstQuirks.SOURCE, "the tree could not be inspected: " + message(e)));
        }
        found.put("parser", parser);
        if (key != null) {
            synchronized (QUIRKS) {
                QUIRKS.put(key, found);
            }
        }
        return found;
    }

    /**
     * What {@code capabilities().astQuirks} says: the sorted labels of the AST quirks that {@link #astQuirks} found present, null when the probe could not
     * run (no parser, the parse failed, the tree could not be inspected): the field is then left out. Never throws.
     *
     * @param hint a class of the engine
     */
    public static List<String> astQuirkLabels(Class<?> hint) {
        try {
            Map<String, Object> found = astQuirks(hint);
            return found.containsKey("error") ? null : AstQuirks.labels(found);
        } catch (RuntimeException | StackOverflowError e) {
            return null;
        }
    }

    /** The parse of a source, copied into maps and lists. */
    static Object parse(Class<?> hint, String path) {
        return compilerParse(hint) ? LegacyParser.tree(hint, path) : astParse(hint, path);
    }

    /** The parse of astFromPath. */
    private static Object astParse(Class<?> hint, String path) {
        Method method = astMethod(hint);
        if (method == null) {
            throw new IllegalStateException("no astFromPath");
        }
        try {
            return Ast.convert(method.invoke(null, path));
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new IllegalStateException(cause.getMessage() == null ? cause.toString() : cause.getMessage(), cause);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e.toString(), e);
        }
    }

    // ---- what depends on the source only ----

    /** What the source says, before anything is counted: nothing in it depends on what ran, so it can be made ahead (see Coverage.cfc). */
    public static final class Prepared {
        private List<Decisions.Decision> decisions;
        private String decisionsError;
        private final boolean withExpressions;
        private Expressions.Expected expected;
        private String expressionsError;
        private List<Integer> stringLines;

        private Prepared(boolean withExpressions) {
            this.withExpressions = withExpressions;
        }

        /** Whether the expressions were looked at too. */
        public boolean hasExpressions() {
            return withExpressions;
        }

        String expectedFailure() {
            return expected != null ? null : (expressionsError == null ? "the expressions were not analysed" : expressionsError);
        }

        /** The reason the statements of the file could not be analysed, null when they could. */
        public String error() {
            return decisionsError;
        }
    }

    /**
     * Parses a file and finds what it says (the decisions of its statements and, with {@code expressions}, the branches inside its
     * expressions and the string expressions). A file that cannot be parsed gives a result with an {@link Prepared#error() error}.
     *
     * @param offsets the statement offsets Lucee logs for the file (the keys are used)
     */
    public static Prepared prepare(Class<?> hint, String path, Map<?, ?> offsets, boolean expressions) {
                Object ast;
        try {
            ast = parse(hint, path);
        } catch (RuntimeException | StackOverflowError e) {
            Prepared failed = new Prepared(expressions);
            failed.decisionsError = message(e);
            return failed;
        }
        String source = null;
        try {
            source = io.github.xdecock.luceecoverage.analysis.EngineCharset.read(hint, path);
        } catch (java.io.IOException | RuntimeException e) {
            // read again, as UTF-8, by the analysis, which says what fails
        }
        return prepare(ast, path, source, offsets, expressions, true);
    }

    /** As above, from a parse that is there already (a converted one); {@code source} is the text under the spans, read from the path when null. */
    public static Prepared prepare(Object ast, String path, String source, Map<?, ?> offsets, boolean expressions) {
        return prepare(ast, path, source, offsets, expressions, true);
    }

    /** As above; {@code conditions} says whether the tested expression of the statements is located (the offsets of the tree can be used). */
    public static Prepared prepare(Object ast, String path, String source, Map<?, ?> offsets, boolean expressions, boolean conditions) {
        Prepared prepared = new Prepared(expressions);
        try {
            prepared.decisions = Decisions.find(ast, offsetSet(offsets), path, source, conditions);
        } catch (RuntimeException | StackOverflowError e) {
            prepared.decisionsError = message(e);
            return prepared;
        }
        if (expressions) {
            try {
                prepared.expected = Expressions.find(ast, path, source);
            } catch (RuntimeException | StackOverflowError e) {
                prepared.expressionsError = message(e);
            }
            try {
                prepared.stringLines = StringExpressions.lines(ast);
            } catch (RuntimeException | StackOverflowError e) {
                // the file keeps the figures of the jumps
            }
        }
        return prepared;
    }

    private static String message(Throwable e) {
        String text = e.getMessage() == null ? e.toString() : e.getMessage();
        return text.length() > 160 ? text.substring(0, 160) : text;
    }

    private static Set<Integer> offsetSet(Map<?, ?> offsets) {
        Set<Integer> keys = new HashSet<>();
        for (Object key : offsets.keySet()) {
            keys.add(Integer.parseInt(String.valueOf(key)));
        }
        return keys;
    }

    private static Map<Integer, Long> offsetHits(Map<?, ?> offsets) {
        Map<Integer, Long> hits = new java.util.HashMap<>();
        for (Map.Entry<?, ?> entry : offsets.entrySet()) {
            hits.put(Integer.parseInt(String.valueOf(entry.getKey())), ((Number) entry.getValue()).longValue());
        }
        return hits;
    }

    /**
     * The lines where a statement ran and another that starts on the same line did not (see {@link io.github.xdecock.luceecoverage.analysis.PartialLines}).
     * Needs no parse, so it is the same on every engine.
     *
     * @param offsets statement offset -> hits
     * @param source  the text of the file as the recorder reads it
     */
    public static List<Map<String, Object>> partialLines(Map<?, ?> offsets, String source) {
        return io.github.xdecock.luceecoverage.analysis.PartialLines.find(offsets, source);
    }

    // ---- counting ----

    /**
     * The branches of a file for what ran: what Coverage.analyzeBranches() adds to a measured file.
     *
     * @param hint        a class of the engine, to parse with when {@code cached} cannot be used
     * @param path        the source
     * @param offsets     statement offset -> hits
     * @param jumps       the conditional jumps of the page with their counts (Coverage.jumps), used when {@code withJumps}
     * @param withJumps   whether the file has jumps (the agent counted some for it: then its expressions are analysed)
     * @param countsJumps whether the agent counts jumps (then the string expressions are listed too)
     * @param cached      what {@link #prepare} gave for this source and these offsets, or null
     * @return a map: {@code error} (the reason, when the statements could not be analysed: nothing else is there) or {@code branches}
     *         (sorted), {@code branchCovered}, {@code branchTotal}, {@code unloggedLines} (the lines of the decisions in the pseudo-constructor, which Lucee never logs: not measured), {@code lineCandidates} (array of {line, hits}, in order: the lines of
     *         the decisions that have no statement of their own, to add as executable when they are not lines yet), and, when the
     *         file has them, {@code expressionUnmeasured}, {@code expressionLinesNotMeasured}, {@code expressionError}
     */
    public static Map<String, Object> analyse(Class<?> hint, String path, Map<?, ?> offsets, List<?> jumps, boolean withJumps, boolean countsJumps, Prepared cached) {
        boolean expressions = countsJumps || withJumps;
        Prepared prepared = cached != null && (!expressions || cached.withExpressions) ? cached : prepare(hint, path, offsets, expressions);
        return count(prepared, offsets, withJumps ? normalise(jumps) : null, countsJumps);
    }

    /** As above, with nothing prepared ahead. */
    public static Map<String, Object> analyse(Class<?> hint, String path, Map<?, ?> offsets, List<?> jumps, boolean withJumps, boolean countsJumps) {
        return analyse(hint, path, offsets, jumps, withJumps, countsJumps, null);
    }

    private static List<Map<String, Object>> normalise(List<?> jumps) {
        if (jumps == null) {
            return null;
        }
        List<Map<String, Object>> list = new ArrayList<>(jumps.size());
        for (Object jump : jumps) {
            Map<String, Object> copy = new java.util.HashMap<>();
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) jump).entrySet()) {
                copy.put(String.valueOf(entry.getKey()).toLowerCase(), entry.getValue());
            }
            list.add(copy);
        }
        return list;
    }

    /** As {@link #analyse} for a source that was prepared, with the jumps as maps of line, opcode, fall and taken. */
    public static Map<String, Object> count(Prepared prepared, Map<?, ?> offsets, List<Map<String, Object>> jumps, boolean countsJumps) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (prepared.decisionsError != null) {
            result.put("error", prepared.decisionsError);
            return result;
        }
        List<Map<String, Object>> decisions = new ArrayList<>();
        List<Branches.Counted> all = Branches.count(prepared.decisions, offsetHits(offsets));
        for (Branches.Counted counted : Branches.measurable(all)) {
            decisions.add(counted.toMap());
        }
        List<Map<String, Object>> unmeasured = null;
        Integer notMeasured = null;
        String expressionError = null;
        if (jumps != null) {
            // Its own failure: a source the expression analysis does not understand keeps the branches of its statements.
            try {
                if (prepared.expectedFailure() != null) {
                    throw new IllegalStateException(prepared.expectedFailure());
                }
                Expressions.Counted inside = Expressions.count(prepared.expected, jumps);
                decisions.addAll(inside.decisions);
                notMeasured = inside.unmeasured.size();
                unmeasured = inside.unmeasured;
            } catch (RuntimeException | StackOverflowError e) {
                // every line that has a jump is a line whose expression branches are not measured
                Set<Number> lines = new HashSet<>();
                for (Map<String, Object> jump : jumps) {
                    lines.add(((Number) jump.get("line")).intValue());
                }
                notMeasured = lines.size();
                unmeasured = new ArrayList<>();
                expressionError = message(e);
            }
        }
        if (countsJumps && prepared.stringLines != null && !prepared.stringLines.isEmpty()) {
            if (unmeasured == null) {
                unmeasured = new ArrayList<>();
            }
            for (Integer line : prepared.stringLines) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("line", line);
                entry.put("expected", 0);
                entry.put("actual", 0);
                entry.put("reason", "string-expression");
                unmeasured.add(entry);
            }
            // a line counted by the jumps and listed here is still counted once per entry
            notMeasured = (notMeasured == null ? 0 : notMeasured) + prepared.stringLines.size();
        }
        result.put("branches", sort(decisions));
        long covered = 0;
        long total = 0;
        List<Object> candidates = new ArrayList<>();
        for (Map<String, Object> decision : decisions) {
            covered += ((Number) decision.get("covered")).longValue();
            long armTotal = ((Number) decision.get("total")).longValue();
            total += armTotal;
            if (armTotal > 0) {
                long hits = ((Number) decision.get("reached")).longValue();
                if (hits < 0) {
                    hits = 0;
                    for (Object arm : (List<?>) decision.get("arms")) {
                        hits = Math.max(hits, ((Number) ((Map<?, ?>) arm).get("hits")).longValue());
                    }
                }
                Map<String, Object> candidate = new LinkedHashMap<>();
                candidate.put("line", decision.get("line"));
                candidate.put("hits", hits);
                candidates.add(candidate);
            }
        }
        result.put("branchCovered", covered);
        result.put("branchTotal", total);
        result.put("lineCandidates", candidates);
        result.put("unloggedLines", Branches.unloggedLines(all));
        if (unmeasured != null) {
            result.put("expressionUnmeasured", unmeasured);
        }
        if (notMeasured != null) {
            result.put("expressionLinesNotMeasured", notMeasured);
        }
        if (expressionError != null) {
            result.put("expressionError", expressionError);
        }
        return result;
    }

    /** The decisions of a file in source order: by line, then where their first span starts, then as they were found. */
    private static List<Map<String, Object>> sort(List<Map<String, Object>> decisions) {
        final class Keyed {
            final Map<String, Object> decision;
            final int line;
            final long at;
            final int index;

            Keyed(Map<String, Object> decision, int index) {
                this.decision = decision;
                this.index = index;
                this.line = ((Number) decision.get("line")).intValue();
                List<?> spans = (List<?>) decision.get("spans");
                long position = 0;
                if (spans != null && !spans.isEmpty()) {
                    Map<?, ?> from = (Map<?, ?>) ((Map<?, ?>) spans.get(0)).get("from");
                    position = ((Number) from.get("line")).longValue() * 100000 + ((Number) from.get("column")).longValue();
                }
                this.at = position;
            }
        }
        List<Keyed> keyed = new ArrayList<>();
        for (int i = 0; i < decisions.size(); i++) {
            keyed.add(new Keyed(decisions.get(i), i));
        }
        keyed.sort(Comparator.<Keyed>comparingInt(k -> k.line).thenComparingLong(k -> k.at).thenComparingInt(k -> k.index));
        List<Map<String, Object>> sorted = new ArrayList<>(keyed.size());
        for (Keyed k : keyed) {
            sorted.add(k.decision);
        }
        return sorted;
    }

    // ---- not instrumented ----

    /**
     * Whether a page that logs nothing has statements that Lucee logs when the execution log is on: a statement in the body of a
     * function (a function, a closure, a lambda, a cffunction), or, in a page that is not a component or an interface, any content that is
     * not whitespace; and, when the agent logs them ({@link Coverage#pseudoConstructorLogged()}), a statement of a component outside its
     * functions (the pseudo-constructor). When the page cannot be parsed, true: nothing proves that it is empty.
     */
    public static boolean hasLoggedStatements(Class<?> hint, String path) {
        Object ast;
        try {
            ast = parse(hint, path);
        } catch (RuntimeException | StackOverflowError e) {
            return true;
        }
        return hasLoggedStatements(ast);
    }

    /** As above, for a parse that is there already (a converted one). */
    public static boolean hasLoggedStatements(Object ast) {
        return LoggedStatements.has(ast, Coverage.pseudoConstructorLogged());
    }
}
