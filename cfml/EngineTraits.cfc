/**
 * What capabilities().limits and capabilities().quirks say about an engine, as a function of its version string and of what the analysis
 * found out about it (docs/usage.md, "limits" and "quirks"). The reference of analysis/EngineTraits.java: the same rule, the same cutoffs
 * (measured on real builds, see CHANGELOG). A build is "before X" when its four numbers, compared in order, are smaller than X's; a
 * suffix (-SNAPSHOT, -RC) is ignored. An engine whose version cannot be read gets none of the version-bound words.
 */
component {

    // the compiler numbers the abort check of a try / finally with the line of the try body's last statement before this build
    variables.tryFinallyNumberingFixed = [7, 1, 2, 81];
    // "do {" is a logged line of its own before this build
    variables.doLineDropped = [7, 1, 2, 81];
    // Lucee 5.3 to 6.0 fail to compile some pages with the execution log on
    variables.logCompileFixed = [6, 1, 0, 0];

    /**
     * @version server.lucee.version
     * @canParse the analysis can parse the sources of the engine (branches is true)
     * @ternaryDuplicated the probe found that a ternary's alternate has the position of its consequent (LDEV-5977)
     * @return array of the words of limits, sorted
     */
    array function limits(required string version, required boolean canParse, required boolean ternaryDuplicated) {
        var found = [];
        if (arguments.canParse && arguments.ternaryDuplicated) {
            found.append("ternary-spans");
        }
        if (arguments.canParse && before(arguments.version, variables.tryFinallyNumberingFixed)) {
            found.append("try-finally-return");
        }
        return found;
    }

    /**
     * The words of quirks. A word that the execution probe (ExecQuirks, the same word) answers is the probe's: "true" puts it in, "false" leaves it out,
     * "unknown", a missing key or no probe at all (the default) keep what the table of builds says. log-compile-failure is answered the same way, by the
     * agent rather than a probe: the caller puts "false" for it when the agent's fresh-labels rewrite is in effect (Coverage.freshLabelsActive()), nothing otherwise
     * (the bundle, freshlabels=off, a refused class, an older agent). Only static-blocks-unlogged and default-arguments-unlogged are conditional so far:
     * the others go through probed() the same way when they become so.
     *
     * @version server.lucee.version
     * @probe struct: word -> "true" | "false" | "unknown" (what ExecQuirks.run() answers; other keys are ignored), empty when no probe ran
     * @return array of the words of quirks, sorted
     */
    array function quirks(required string version, struct probe = {}) {
        var found = [];
        if (isNull(parse(arguments.version))) {
            return found;
        }
        // the parser folds consecutive text and constant expressions of a cfoutput into one statement: found by running it, said when the probe could not tell
        if (probed("constant-output-merged", true, arguments.probe)) {
            found.append("constant-output-merged");
        }
        // a literal default is logged by the agent started with defaults=all (not by default, nor by the bundle): found by running it, not assumed
        if (probed("default-arguments-unlogged", true, arguments.probe)) {
            found.append("default-arguments-unlogged");
        }
        if (before(arguments.version, variables.doLineDropped)) {
            found.append("do-statement-logged");
        }
        // the table says it for 5.3 to 6.0; the agent's fresh-labels rewrite avoids it (the caller says so with "false"), the bundle cannot
        if (before(arguments.version, variables.logCompileFixed) && probed("log-compile-failure", true, arguments.probe)) {
            found.append("log-compile-failure");
        }
        // a static { } block is logged where the agent rewrites Lucee's ExpressionUtil, not with the bundle (no ASM) or pseudoconstructor=off: found by running it, not assumed
        if (probed("static-blocks-unlogged", true, arguments.probe)) {
            found.append("static-blocks-unlogged");
        }
        return found;
    }

    /** What the probe says of the word ("true" / "false"), else the fallback (the answer of the table of builds, or the unconditional one). */
    boolean function probed(required string word, required boolean fallback, struct probe = {}) {
        if (structKeyExists(arguments.probe, arguments.word)) {
            var answer = arguments.probe[arguments.word];
            if (isSimpleValue(answer) && (answer == "true" || answer == "false")) {
                return answer == "true";
            }
        }
        return arguments.fallback;
    }

    /** Whether the version is readable and smaller than the cutoff. */
    boolean function before(required string version, required array cutoff) {
        var v = parse(arguments.version);
        if (isNull(v)) {
            return false;
        }
        for (var i = 1; i <= 4; i++) {
            if (v[i] != arguments.cutoff[i]) {
                return v[i] < arguments.cutoff[i];
            }
        }
        return false;
    }

    /** The four numbers of "7.1.2.80-SNAPSHOT" (a missing one is 0); null when the text does not start with major.minor. */
    any function parse(required string version) {
        var parts = listToArray(listFirst(trim(arguments.version), "- +"), ".", true);
        if (arrayLen(parts) < 2) {
            return javacast("null", 0);
        }
        var numbers = [0, 0, 0, 0];
        for (var i = 1; i <= min(4, arrayLen(parts)); i++) {
            if (!reFind("^[0-9]+$", parts[i])) {
                return javacast("null", 0);
            }
            numbers[i] = int(parts[i]);
        }
        return numbers;
    }
}
