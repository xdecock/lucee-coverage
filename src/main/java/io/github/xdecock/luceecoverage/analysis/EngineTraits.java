package io.github.xdecock.luceecoverage.analysis;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * What {@code capabilities().limits} and {@code capabilities().quirks} say about an engine, as a function of its version string and of
 * what the analysis found out about it (see docs/usage.md, "limits" and "quirks"). The words are fixed and sorted; an engine whose version
 * cannot be read gets none of the version-bound ones. The same rule is in cfml/EngineTraits.cfc, which stays the reference (the equivalence
 * run compares both on a table, see test/branches/equivalence).
 *
 * <p>The cutoffs are the ones measured on real builds (see CHANGELOG): a build is "before X" when its four numbers, compared in order, are
 * smaller than X's; a suffix ({@code -SNAPSHOT}, {@code -RC}...) is ignored.
 */
public final class EngineTraits {

    /** The compiler numbers the abort check of a try / finally with the line of the try body's last statement before this build (first fixed: 7.1.2.81). */
    static final int[] TRY_FINALLY_NUMBERING_FIXED = {7, 1, 2, 81};
    /** {@code do {} } is a logged line of its own before this build (first build without: 7.1.2.81). */
    static final int[] DO_LINE_DROPPED = {7, 1, 2, 81};
    /** Lucee 5.3 to 6.0 fail to compile some pages with the execution log on (6.1.2.47 does not: first build looked at). */
    static final int[] LOG_COMPILE_FIXED = {6, 1, 0, 0};

    private EngineTraits() {
    }

    /**
     * The words of {@code limits}: what the figures cannot show.
     *
     * @param luceeVersion {@code server.lucee.version}
     * @param canParse the analysis can parse the sources of the engine ({@code branches} true)
     * @param ternaryDuplicated the probe found that the engine's AST gives a ternary's alternate the position of its consequent (LDEV-5977)
     */
    public static List<String> limits(String luceeVersion, boolean canParse, boolean ternaryDuplicated) {
        List<String> found = new ArrayList<>();
        if (canParse && ternaryDuplicated) {
            found.add("ternary-spans");
        }
        if (canParse && before(luceeVersion, TRY_FINALLY_NUMBERING_FIXED)) {
            found.add("try-finally-return");
        }
        return found;
    }

    /** The words of {@code quirks} with no probe: what the table of builds says (and every conditional word present). */
    public static List<String> quirks(String luceeVersion) {
        return quirks(luceeVersion, null);
    }

    /**
     * The words of {@code quirks}: what the engine does that explains a surprising figure without making one wrong. Sorted. A word that the
     * execution probe ({@code ExecQuirks}, the same word) answers is the probe's: "true" puts it in, "false" leaves it out, "unknown", a
     * missing key or no probe keep what the table of builds says. {@code log-compile-failure} is answered the same way, by the agent
     * rather than a probe: the caller puts "false" for it when the agent's fresh-labels rewrite is in effect
     * ({@code Coverage.freshLabelsActive()}), nothing otherwise (the bundle, {@code freshlabels=off}, a refused class, an older agent). Only {@code static-blocks-unlogged} and {@code default-arguments-unlogged} are conditional so far: the others go
     * through {@link #probed} the same way when they become so.
     *
     * @param luceeVersion {@code server.lucee.version}
     * @param probe word -> "true" | "false" | "unknown" (what {@code ExecQuirks} answers; other keys are ignored), or null when no probe ran
     */
    public static List<String> quirks(String luceeVersion, Map<String, ?> probe) {
        List<String> found = new ArrayList<>();
        if (parse(luceeVersion) == null) {
            return found;
        }
        // the parser folds consecutive text and constant expressions of a cfoutput into one statement: found by running it, said when the probe could not tell
        if (probed("constant-output-merged", true, probe)) {
            found.add("constant-output-merged");
        }
        // a literal default is logged by the agent started with defaults=all (not by default, nor by the bundle): found by running it, not assumed
        if (probed("default-arguments-unlogged", true, probe)) {
            found.add("default-arguments-unlogged");
        }
        if (before(luceeVersion, DO_LINE_DROPPED)) {
            found.add("do-statement-logged");
        }
        // the table says it for 5.3 to 6.0; the agent's fresh-labels rewrite avoids it (the caller says so with "false"), the bundle cannot
        if (before(luceeVersion, LOG_COMPILE_FIXED) && probed("log-compile-failure", true, probe)) {
            found.add("log-compile-failure");
        }
        // a static { } block is logged where the agent rewrites Lucee's ExpressionUtil, not with the bundle (no ASM) or pseudoconstructor=off: found by running it, not assumed
        if (probed("static-blocks-unlogged", true, probe)) {
            found.add("static-blocks-unlogged");
        }
        return found;
    }

    /** What the probe says of the word ("true" / "false"), else the fallback (the answer of the table of builds, or the unconditional one). */
    static boolean probed(String word, boolean fallback, Map<String, ?> probe) {
        Object answer = probe == null ? null : probe.get(word);
        if ("true".equals(answer)) {
            return true;
        }
        if ("false".equals(answer)) {
            return false;
        }
        return fallback;
    }

    /** Whether the version is readable and smaller than the cutoff. An unreadable version is not before anything. */
    static boolean before(String version, int[] cutoff) {
        int[] v = parse(version);
        if (v == null) {
            return false;
        }
        for (int i = 0; i < 4; i++) {
            if (v[i] != cutoff[i]) {
                return v[i] < cutoff[i];
            }
        }
        return false;
    }

    /** The four numbers of "7.1.2.80-SNAPSHOT" (a missing one is 0), null when the text does not start with major.minor. */
    static int[] parse(String version) {
        if (version == null) {
            return null;
        }
        String[] parts = version.trim().split("[-+ ]", 2)[0].split("\\.");
        if (parts.length < 2) {
            return null;
        }
        int[] numbers = new int[4];
        for (int i = 0; i < 4 && i < parts.length; i++) {
            try {
                numbers[i] = Integer.parseInt(parts[i]);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return numbers;
    }
}
