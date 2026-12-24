/**
 * PROTOTYPE, internal, not wired into capabilities(): what the execution log of the running engine does with four constructs, found by running
 * ExecProbeSubject.cfc once in a scratch request and reading the lines the log recorded for it. A feature test: recorded lines and the marks of
 * the probe's own text, no version number. The reference of ExecQuirks.java (interpret): the same rule, the same words.
 *
 *   do-statement-logged         "true": the line of `do {` has a statement of its own
 *   default-arguments-unlogged  "true": the literal default value alone on its line has none (the agent logs it with defaults=all; the expression default control,
 *                               default-expression, is in the evidence only)
 *   static-blocks-unlogged      "true": the statement inside static { } has none
 *   try-finally-return          "true": the return of a try / finally carries two conditional jumps (needs the agent started with =expressions)
 *   constant-output-merged      "true": of two constants on consecutive lines of a cfoutput (ExecProbeTemplate.cfm) the second has none
 * Each is "true", "false" or "unknown" (no recorder, the probe did not run, a control line was not recorded). Without the agent or the bundle's log
 * it is all "unknown" and nothing runs.
 *
 * Nothing it records reaches a capture: the subject runs in a scratch request (Requests.scratch), which is nowhere in the capture's counters,
 * requests or reads, and records even when no capture is on. The answer is a fact of the engine: kept for the JVM (Java side).
 */
component {

    variables.words = ["do-statement-logged", "default-arguments-unlogged", "static-blocks-unlogged", "try-finally-return", "constant-output-merged"];
    variables.mark = "// @";

    /** The marks of the subject: name -> line (1-based). */
    struct function marks(required string source) {
        var found = {};
        var lines = listToArray(arguments.source, chr(10), true);
        for (var i = 1; i <= arrayLen(lines); i++) {
            var m = reFind("// @([a-z-]+)\s*$", lines[i], 1, true);
            if (m.pos[1] > 0) {
                found[mid(lines[i], m.pos[2], m.len[2])] = i;
            }
        }
        return found;
    }

    /**
     * The rule, from what was recorded.
     *
     * @source     text of the subject
     * @offsets    struct: statement offset (0-based) as a string -> hits (what fileHits().offsets says)
     * @staticRan  the static block ran while the scratch request was open
     * @jumpLines  array of the lines of the conditional jumps of the page, or null where they are not counted
     * @template        text of ExecProbeTemplate.cfm, absent when it was not read
     * @templateOffsets the statement offsets of the template, as @offsets
     * @return struct: the five words ("true", "false", "unknown"), evidence (struct), lines (struct: line -> hits)
     */
    struct function interpret(required string source, required struct offsets, required boolean staticRan, any jumpLines, string template = "", struct templateOffsets = {}) {
        var mark = marks(arguments.source);
        var starts = [1];
        for (var i = 1; i <= len(arguments.source); i++) {
            if (mid(arguments.source, i, 1) == chr(10)) {
                starts.append(i + 1);
            }
        }
        var byLine = {};
        for (var offset in arguments.offsets) {
            var line = 1;
            while (line < arrayLen(starts) && starts[line + 1] <= int(offset) + 1) {
                line++;
            }
            byLine[line] = (byLine[line] ?: 0) + arguments.offsets[offset];
        }
        var out = {};
        var evidence = {};
        for (var word in variables.words) {
            out[word] = "unknown";
        }
        var doRan = ran(byLine, mark, "do-body");
        var defaultsRan = ran(byLine, mark, "default-body");
        var tryRan = ran(byLine, mark, "tf-return");
        if (!doRan) {
            evidence["do-statement-logged"] = "control line do-body not recorded: the probe did not run, or the log is off";
        } else {
            var logged = structKeyExists(byLine, mark["do-open"]);
            out["do-statement-logged"] = logged ? "true" : "false";
            evidence["do-statement-logged"] = "do-open line " & mark["do-open"] & (logged ? " has " : " has no ") & "statement";
        }
        if (!defaultsRan) {
            evidence["default-arguments-unlogged"] = "control line default-body not recorded";
        } else {
            logged = structKeyExists(byLine, mark["default"]);
            out["default-arguments-unlogged"] = logged ? "false" : "true";
            evidence["default-arguments-unlogged"] = "default line " & mark["default"] & (logged ? " has " : " has no ") & "statement"
                & (structKeyExists(mark, "default-expression") ? "; expression default line " & mark["default-expression"] & (structKeyExists(byLine, mark["default-expression"]) ? " has " : " has no ") & "statement" : "");
        }
        if (!arguments.staticRan || !doRan) {
            evidence["static-blocks-unlogged"] = !arguments.staticRan ? "the static block did not run inside the probe" : "control line do-body not recorded";
        } else {
            logged = structKeyExists(byLine, mark["static"]);
            out["static-blocks-unlogged"] = logged ? "false" : "true";
            evidence["static-blocks-unlogged"] = "static line " & mark["static"] & (logged ? " has " : " has no ") & "statement";
        }
        if (isNull(arguments.jumpLines)) {
            evidence["try-finally-return"] = "the jumps are not counted here (needs the agent started with =expressions)";
        } else if (!tryRan) {
            evidence["try-finally-return"] = "control line tf-return not recorded";
        } else {
            var n = 0;
            for (var jl in arguments.jumpLines) {
                if (jl == mark["tf-return"]) {
                    n++;
                }
            }
            evidence["try-finally-return"] = n & " conditional jump(s) on line " & mark["tf-return"];
            if (n >= 1) {
                out["try-finally-return"] = n >= 2 ? "true" : "false";
            }
        }
        var constant = constantMerged(arguments.template, arguments.templateOffsets);
        out["constant-output-merged"] = constant.state;
        evidence["constant-output-merged"] = constant.evidence;
        out["evidence"] = evidence;
        out["lines"] = byLine;
        return out;
    }

    /** The word of the template: the lines are found by the text of the second constant and of the control. */
    private struct function constantMerged(required string source, required struct offsets) {
        var nextLine = 0;
        var controlLine = 0;
        var lines = listToArray(arguments.source, chr(10), true);
        for (var i = 1; i <= arrayLen(lines); i++) {
            if (find('##"fold-next"##', lines[i])) {
                nextLine = i;
            }
            if (find("##probeControl##", lines[i])) {
                controlLine = i;
            }
        }
        var byLine = {};
        for (var offset in arguments.offsets) {
            var before = int(offset) > 0 ? left(arguments.source, int(offset)) : "";
            var line = len(before) - len(replace(before, chr(10), "", "all")) + 1;
            byLine[line] = (byLine[line] ?: 0) + arguments.offsets[offset];
        }
        if (!nextLine || !controlLine || !structKeyExists(byLine, controlLine) || byLine[controlLine] == 0) {
            return {state: "unknown", evidence: "control line of the template not recorded"};
        }
        var own = structKeyExists(byLine, nextLine);
        return {state: own ? "false" : "true", evidence: "second constant, line " & nextLine & (own ? " has " : " has no ") & "statement"};
    }

    private boolean function ran(required struct byLine, required struct mark, required string name) {
        return structKeyExists(arguments.mark, arguments.name) && structKeyExists(arguments.byLine, arguments.mark[arguments.name]) && arguments.byLine[arguments.mark[arguments.name]] > 0;
    }

    /** All unknown, with the reason. */
    struct function unknown(required string reason) {
        var out = {};
        for (var word in variables.words) {
            out[word] = "unknown";
        }
        out["reason"] = arguments.reason;
        return out;
    }

    /**
     * Runs the probe (once per JVM: the answer is kept by the recorder) and answers.
     *
     * @force run it again (the measurements); the static block then does not run again and its word is "unknown"
     */
    struct function run(boolean force = false) {
        var j = "";
        try {
            j = createObject("java", "io.github.xdecock.luceecoverage.ExecQuirks");
        } catch (any e) {
            return unknown("no recorder");
        }
        var known = j.cached();
        if (!arguments.force && !isNull(known)) {
            return copy(known);
        }
        // one probe at a time (a lock of the Java side: the lock tag costs 15 to 35 ms on its first use): a second first call waits and reads the answer
        // of the first, it would otherwise run the subject again, whose static block runs once per class, and keep a wrong static-blocks-unlogged
        var locked = true;
        try {
            locked = j.lock(120000);
        } catch (any e) {
            // an older recorder has no lock: the probe runs unguarded, as it did
        }
        if (!locked) {
            return unknown("the probe is busy");
        }
        var answer = "";
        try {
            known = j.cached();
            // (no return inside the try / finally: Lucee 5.3 to 6.0 cannot compile a page that has one with the execution log on)
            answer = (!arguments.force && !isNull(known)) ? copy(known) : probeOnce(j, isNull(known));
        } finally {
            unlockQuietly(j);
        }
        return answer;
    }

    private void function unlockQuietly(required any j) {
        try {
            arguments.j.unlock();
        } catch (any e) {
            // no lock was taken
        }
    }

    /** Runs the subject in a scratch request and reads what it logged. */
    private struct function probeOnce(required any j, required boolean first) {
        var path = getDirectoryFromPath(getCurrentTemplatePath()) & "ExecProbeSubject.cfc";
        var scratch = "";
        try {
            scratch = arguments.j.begin(getPageContext());
        } catch (any e) {
            return unknown("no execution log on this request");
        }
        var found = "";
        try {
            new ExecProbeSubject().run();
        } catch (any e) {
            // finish() says what it could read
        } finally {
            found = arguments.j.finish(scratch, path, arguments.first);
        }
        return copy(found);
    }

    /** The answer of the Java side as a struct of the engine. */
    private struct function copy(required any found) {
        var out = {};
        for (var key in arguments.found) {
            var value = arguments.found[key];
            out[key] = isSimpleValue(value) ? value : duplicate(value);
        }
        return out;
    }
}
