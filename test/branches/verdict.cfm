<cfscript>
// What statements.sh and engines-70x.sh ask a server to judge: the answers of the engine under test, posted back as form fields, are compared with what
// each script expects. ?check=blocked (field actual), capabilities (fields caps and probe, the pins of ../astquirks-expected.txt) or engine (fields page,
// version, branches, reason, parser). Answers one line, "lucee ..." with " WRONG {...}" after it when something differs (or "WRONG ..."), then "VERDICT-END".
// An answer that is not what is expected at all (not JSON, a key missing) is an exception: no "VERDICT-END", and the script fails.
header name="Content-Type" value="text/plain; charset=utf-8";

// got and want as JSON texts, so that 1, "1" and true stay apart from each other and capitals count
function differs(got, want) {
    var a = isNull(arguments.got) ? "null" : serializeJSON(arguments.got);
    var b = isNull(arguments.want) ? "null" : serializeJSON(arguments.want);
    return compare(a, b) != 0;
}
function expect(required struct bad, required string name, got, want) {
    if (differs(arguments.got ?: nullValue(), arguments.want ?: nullValue())) arguments.bad[arguments.name] = {"got": arguments.got ?: nullValue(), "want": arguments.want ?: nullValue()};
}
function pair(required struct bad, required string name, got, want) { // the same, as [got, want]
    if (differs(arguments.got ?: nullValue(), arguments.want ?: nullValue())) arguments.bad[arguments.name] = [arguments.got ?: nullValue(), arguments.want ?: nullValue()];
}
function json(required string text) {
    if (!reFind('^\s*\{', arguments.text) || !isJSON(arguments.text)) throw(message = "not a JSON object");
    return deserializeJSON(arguments.text);
}
function sortedWords(required array a) {
    var out = duplicate(arguments.a);
    arraySort(out, "text");
    return out;
}
// a list as the scripts have always printed it: ['a', 'b']
function listed(a) {
    if (isNull(arguments.a)) return "None";
    return arrayLen(arguments.a) ? "['" & arrayToList(arguments.a, "', '") & "']" : "[]";
}
function yesNo(v) { return isNull(arguments.v) ? "None" : (arguments.v ? "True" : "False"); }
function wrong(required struct bad) { return structCount(arguments.bad) ? " WRONG " & serializeJSON(arguments.bad) : ""; }

// an engine whose pages cannot load the recorder: begin() says so, and capabilities() too
function blocked(required string actual) {
    var head = listFirst(arguments.actual, chr(10));
    var c = json(listRest(arguments.actual, chr(10)));
    var ok = compare(head, "begin: lucee.coverage.engine") == 0 && compare(c.recorder, "blocked") == 0
        && listFind("recorder-blocked,engine-without-ast", c.expressionsReason) && !differs(c.expressions, false) && !differs(c.apiVersion, deserializeJSON("1"));
    return ok ? "lucee " & c.lucee & " recorder=blocked: begin() says lucee.coverage.engine" : "WRONG " & left(arguments.actual, 300);
}

// before Lucee 6.1: a try or a loop in a finally does not compile with the execution log on
function compareVersionBefore(required string version) {
    return val(listGetAt(arguments.version, 1, ".")) < 6 || (val(listGetAt(arguments.version, 1, ".")) == 6 && val(listGetAt(arguments.version, 2, ".")) < 1);
}
function capabilities(required string caps, required string probe) {
    var c = json(arguments.caps);
    // the numbers of the version of the engine, to say which words of limits and quirks it has (the table of docs/usage.md: not read from the implementation under test)
    var v = listToArray(listFirst(c.lucee, "-"), ".");
    var before = false;
    var first = [7, 1, 2, 81];
    var decided = false;
    for (var i = 1; i <= 4 && !decided; i++) {
        if (i > arrayLen(v)) { before = true; decided = true; }
        else if (val(v[i]) != first[i]) { before = val(v[i]) < first[i]; decided = true; }
    }
    var astPath = compare(c.parser, "astFromPath") == 0;
    var limits = [];
    if (astPath && left(c.lucee, 4) == "7.0.") arrayAppend(limits, "ternary-spans");
    if (before) arrayAppend(limits, "try-finally-return");
    var quirks = ["default-arguments-unlogged"];
    if (before) arrayAppend(quirks, "do-statement-logged");
    // the same on every engine that can run the agent, with astFromPath or the compiler of the engine (the agent has no "expressions" argument here)
    var want = deserializeJSON('{"apiVersion": 1, "branches": true, "expressions": false, "spans": true, "offsets": true, "analysis": "java", "pseudoConstructorLogged": true,
        "partialLines": true, "expressionsReason": "agent-not-started-with-expressions", "recorder": "ok"}');
    if (compareVersionBefore(c.lucee)) arrayAppend(quirks, "log-compile-failure");
    arrayAppend(quirks, "static-blocks-unlogged");
    want["limits"] = limits;
    want["quirks"] = quirks;
    var bad = {};
    for (var k in want) pair(bad, k, structKeyExists(c, k) ? c[k] : nullValue(), want[k]);
    // astQuirks (the labels of the AST quirks the static probe found, sorted): the facts of the committed probe on the builds it was run on (contract 3.7), in
    // astquirks-expected.txt (written there, not read from the implementation under test; the same file gives the contract its "known absent on" column, see
    // astquirks-table.sh): present, absent or unknown per word, checked against the raw answer of the probe too; another build is only checked for a sorted list of known labels
    var all = [];
    var known = {};
    for (var line in listToArray(fileRead(getDirectoryFromPath(getCurrentTemplatePath()) & "astquirks-expected.txt", "utf-8"), chr(10))) {
        var parts = listToArray(trim(line), " " & chr(9) & chr(13));
        if (!arrayLen(parts) || left(parts[1], 1) == "##") continue;
        if (parts[1] == "words") { all = parts; arrayDeleteAt(all, 1); continue; }
        var state = {};
        for (var i = 2; i <= arrayLen(parts); i++) {
            var words = listRest(parts[i], ":");
            state[listFirst(parts[i], ":")] = words == "-" ? [] : listToArray(words);
        }
        known[parts[1]] = state;
    }
    var raw = {};
    try { raw = json(arguments.probe); } catch (any e) {}
    var got = structKeyExists(c, "astQuirks") ? c.astQuirks : nullValue();
    if (structKeyExists(known, c.lucee)) {
        var pins = known[c.lucee];
        pair(bad, "astQuirks", isNull(got) ? nullValue() : got, sortedWords(pins.present));
        var pinned = {};
        for (var kind in ["present", "absent", "unknown"]) for (var word in pins[kind]) pinned[word] = kind;
        var said = {"true": "present", "false": "absent", "unknown": "unknown"};
        var differing = {};
        for (var n = 1; n <= arrayLen(all); n++) {
            var label = all[n];
            var answer = structKeyExists(raw, "q" & n) ? raw["q" & n] : "";
            var seen = isInstanceOf(answer, "java.lang.String") && listFind("true,false,unknown", answer) ? said[answer] : "?";
            var expected = structKeyExists(pinned, label) ? pinned[label] : "";
            if (compare(seen, expected) != 0) differing[label] = [seen, expected];
        }
        if (structCount(differing) || structCount(pinned) != arrayLen(all)) bad["astProbe"] = differing;
    } else {
        var ok = !isNull(got) && isArray(got);
        if (ok) {
            ok = !differs(got, sortedWords(got));
            for (var word in got) if (!arrayFind(all, word)) ok = false;
        }
        if (!ok) bad["astQuirks"] = [got ?: nullValue(), "a sorted list of known labels"];
    }
    // where the tree comes from: an engine without astFromPath has the compiler (7.0.0.296 to 7.0.1.50 have astFromPath but use the compiler too: the probe found no positions)
    if ((!astPath && compare(c.parser, "compiler") != 0) || (!c.astFromPath && compare(c.parser, "compiler") != 0)) bad["parser"] = [c.parser, "compiler, or astFromPath on an engine that has it"];
    return "lucee " & c.lucee & " astFromPath=" & yesNo(c.astFromPath) & " expressionsReason=" & c.expressionsReason & wrong(bad);
}

function engine(required string page, required boolean wantBranches, required string wantReason, required string wantVersion, required string wantParser) {
    var r = {};
    try { r = json(arguments.page); }
    catch (any e) { return "WRONG the page did not answer JSON: " & replace(left(arguments.page, 300), chr(10), " ", "all"); }
    var c = r.capabilities;
    var one = deserializeJSON("[1, 3]");
    var bad = {};
    expect(bad, "lucee", listFirst(r.lucee, "-"), arguments.wantVersion);
    expect(bad, "recorder", c.recorder ?: nullValue(), "ok");
    expect(bad, "begin", r.begin, "ok");
    expect(bad, "parser", c.parser ?: nullValue(), arguments.wantParser);
    // the limit of the astFromPath tree (LDEV-5977); the compiler path has none
    // (and try-finally-return on every build here: they are all before Lucee 7.1.2.81; the quirks: the table of docs/usage.md)
    var limits = arguments.wantParser == "astFromPath" ? ["ternary-spans", "try-finally-return"] : ["try-finally-return"];
    expect(bad, "limits", c.limits ?: nullValue(), limits);
    expect(bad, "quirks", c.quirks ?: nullValue(), ["default-arguments-unlogged", "do-statement-logged", "static-blocks-unlogged"]); // the probe saw the static block logged (the agent rewrites ExpressionUtil)
    var want = deserializeJSON('{"analysis": "java", "partialLines": true, "pseudoConstructorLogged": true, "expressions": false}');
    want["apiVersion"] = one[1];
    want["branches"] = deserializeJSON(arguments.wantBranches ? "true" : "false");
    want["spans"] = want["branches"];
    want["offsets"] = want["branches"];
    want["expressionsReason"] = arguments.wantReason;
    for (var k in want) expect(bad, k, structKeyExists(c, k) ? c[k] : nullValue(), want[k]);
    // the page was recorded: Calc.cfc ran sign() three times, the first if (line 4) is tested each time
    var lines = r.lines ?: {};
    expect(bad, "hits of line 4", structKeyExists(lines, "4") ? lines["4"] : nullValue(), one[2]);
    if (!structCount(lines)) bad["recorded lines"] = {"got": false, "want": true};
    var decisions = arguments.wantBranches ? ["if line 4 reached=3 then:2,else:1 covered 2/2", "if line 6 reached=1 then:1,else:0 covered 1/2"] : [];
    expect(bad, "decisions", r.decisions ?: nullValue(), decisions);
    return "lucee " & r.lucee & " astFromPath=" & yesNo(structKeyExists(c, "astFromPath") ? c.astFromPath : nullValue()) & " limits=" & listed(structKeyExists(c, "limits") ? c.limits : nullValue())
        & " lines=" & structCount(lines) & " decisions=" & arrayLen(r.decisions ?: []) & wrong(bad);
}

switch (url.check ?: "") {
    case "blocked": verdict = blocked(form.actual); break;
    case "capabilities": verdict = capabilities(form.caps, form.probe); break;
    case "engine": verdict = engine(form.page, form.branches == "true", form.reason, form.version, form.parser); break;
    default: throw(message = "which check?");
}
writeOutput(verdict & chr(10) & "VERDICT-END");
</cfscript>
