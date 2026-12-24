<cfscript>
// Checks (or, with ?record=1, rewrites) the answers of test/execprobe/run.sh against expected-<series>.txt, next to this page. run.sh posts its output as the body:
// "== <image> <mode> <scenario>" headers, each followed by the page's answer. An answer is reduced to what it says about the engine and the recorder: the timings,
// the capture counter, the lines of the probe and its evidence texts are dropped, the engine is not part of it (it names the file: <series> is major.minor of the
// engine the answers say). Sections are keyed by "<mode> <scenario>"; record merges what it read into the file, the check compares each section it read.
// A series without an expected file is not an error of the engine: it is said and the check passes (NOEXPECT).
// Answers "CHECK-EXIT <status>" (for record: then "CHECK-FILE <name> <sections read>"), the lines to print (for record: the new content of the file), "CHECK-END".
setting requestTimeout=300;
header name="Content-Type" value="text/plain; charset=utf-8";
NL = chr(10);
MODES = ["none", "nopseudo", "nofresh", "agent", "expressions", "bundle"];
SCENARIOS = ["boot", "caps", "concurrent", "live", "stopped", "requests", "static", "force", "twice"];
here = getDirectoryFromPath(getCurrentTemplatePath());

// a JSON string as the expected files have them: ASCII only, the rest as \uXXXX
function quoted(required string s) {
    var out = createObject("java", "java.lang.StringBuilder").init('"');
    for (var i = 1; i <= len(arguments.s); i++) {
        var c = mid(arguments.s, i, 1);
        var n = asc(c);
        if (n == 34 || n == 92) out.append(chr(92) & c);
        else if (n == 10) out.append("\n");
        else if (n == 13) out.append("\r");
        else if (n == 9) out.append("\t");
        else if (n == 8) out.append("\b");
        else if (n == 12) out.append("\f");
        else if (n < 32 || n > 126) out.append("\u" & right("000" & lCase(formatBaseN(n, 16)), 4));
        else out.append(c);
    }
    return out.append('"').toString();
}
function sortedKeys(required struct s) {
    var keys = structKeyArray(arguments.s);
    arraySort(keys, "text"); // by code point: capitals first
    return keys;
}
// the canonical text of a value: keys sorted, ", " and ": " between them. The comparison of two answers is the comparison of these texts.
function canon(v) {
    if (isNull(arguments.v)) return "null";
    var items = [];
    if (isStruct(arguments.v)) {
        for (var k in sortedKeys(arguments.v)) arrayAppend(items, quoted(k) & ": " & canon(arguments.v[k] ?: nullValue()));
        return "{" & arrayToList(items, ", ") & "}";
    }
    if (isArray(arguments.v)) {
        for (var i = 1; i <= arrayLen(arguments.v); i++) arrayAppend(items, canon(arrayIsDefined(arguments.v, i) ? arguments.v[i] : nullValue()));
        return "[" & arrayToList(items, ", ") & "]";
    }
    if (isInstanceOf(arguments.v, "java.lang.Boolean")) return arguments.v ? "true" : "false";
    if (isInstanceOf(arguments.v, "java.lang.Number")) return arguments.v == int(arguments.v) ? numberFormat(arguments.v, "0") : toString(arguments.v);
    return quoted(toString(arguments.v));
}
// the answer without what differs from one run to the next
function clean(v) {
    if (isNull(arguments.v)) return nullValue();
    if (isStruct(arguments.v)) {
        var out = {};
        for (var k in structKeyArray(arguments.v)) {
            if (listFind("ms,capture,engine,evidence", k) || (len(k) >= 3 && compare(right(k, 3), "_ms") == 0)) continue;
            if (compare(k, "lines") == 0 && structKeyArray(arguments.v).findNoCase("evidence")) continue;
            out[k] = clean(arguments.v[k] ?: nullValue());
        }
        return out;
    }
    if (isArray(arguments.v)) {
        var list = [];
        for (var i = 1; i <= arrayLen(arguments.v); i++) list[i] = clean(arrayIsDefined(arguments.v, i) ? arguments.v[i] : nullValue());
        return list;
    }
    return arguments.v;
}
// JSON as jq prints it, or one of its other values: CFML's own reader also takes what is not JSON
function parsed(required string text) {
    if (!reFind('^(\{|\[|"|-?[0-9]|true$|false$|null$)', arguments.text) || !isJSON(arguments.text)) return {"ok": false};
    try { return {"ok": true, "data": deserializeJSON(arguments.text)}; }
    catch (any e) { return {"ok": false}; }
}
function squeeze(required string s) { return trim(reReplace(arguments.s, "[[:space:]]+", " ", "all")); }
// an answer -> its text in the expected file, and the engine it says
function reduce(required string body) {
    var b = trim(arguments.body);
    var p = parsed(b);
    if (!p.ok) {
        var text = reReplace(b, "<[^>]*>", " ", "all");
        var m = createObject("java", "java.util.regex.Pattern").compile("(?s)Message\s+(.*?)\s+(Detail|Stacktrace|Java Stacktrace)").matcher(text);
        if (m.find()) text = m.group(1);
        text = reReplace(text, "[[:space:]]+", " ", "all");
        return {"text": "NOT JSON: " & trim(left(text, 160)), "engine": ""};
    }
    var engine = "";
    if (!isNull(p.data) && isStruct(p.data) && structKeyExists(p.data, "engine")) engine = p.data.engine;
    return {"text": canon(isNull(p.data) ? nullValue() : clean(p.data)), "engine": engine};
}
// the blocks of a text that start with "== ": [ {head, body} ]
function blocks(required string text) {
    var out = [];
    var current = {};
    var lines = listToArray(arguments.text, chr(10), true);
    var found = false;
    for (var line in lines) {
        if (left(line, 3) == "== ") {
            if (found) arrayAppend(out, current);
            current = {"head": mid(line, 4, len(line)), "body": []};
            found = true;
        } else if (found) arrayAppend(current.body, line);
    }
    if (found) arrayAppend(out, current);
    for (var block in out) block.body = arrayToList(block.body, chr(10));
    return out;
}
function words(required string head) { return listToArray(trim(reReplace(arguments.head, "[[:space:]]+", " ", "all")), " "); }
function rank(required array list, required string word) {
    var n = arrayFind(list, word);
    return numberFormat(n ? n : 99, "00");
}
// "<mode> <scenario>" keys in the order of the file
function ordered(required struct sections, required array seen) {
    var ranked = [];
    for (var i = 1; i <= arrayLen(arguments.seen); i++) {
        var w = words(arguments.seen[i]);
        arrayAppend(ranked, rank(MODES, w[1]) & rank(SCENARIOS, w[2]) & numberFormat(i, "000000") & "|" & arguments.seen[i]);
    }
    arraySort(ranked, "text");
    var out = [];
    for (var r in ranked) arrayAppend(out, listRest(r, "|"));
    return out;
}
function add(required struct into, required array seen, required string key, required string value) {
    if (!structKeyExists(arguments.into, arguments.key)) arrayAppend(arguments.seen, arguments.key);
    arguments.into[arguments.key] = arguments.value;
}
function walk(a, b, required string path, required array out) {
    if (!isNull(arguments.a) && !isNull(arguments.b) && isStruct(arguments.a) && isStruct(arguments.b)) {
        var all = duplicate(arguments.a);
        structAppend(all, arguments.b);
        for (var k in sortedKeys(all)) {
            walk(structKeyExists(arguments.a, k) ? arguments.a[k] : "<absent>", structKeyExists(arguments.b, k) ? arguments.b[k] : "<absent>", arguments.path & "/" & k, arguments.out);
        }
        return;
    }
    var left_ = isNull(arguments.a) ? "null" : canon(arguments.a);
    var right_ = isNull(arguments.b) ? "null" : canon(arguments.b);
    if (compare(left_, right_) != 0) arrayAppend(arguments.out, "  " & (len(arguments.path) ? arguments.path : "/") & ": expected " & left_ & ", got " & right_);
}
function answer(required numeric status, required array lines, string head = "") {
    writeOutput("CHECK-EXIT " & arguments.status & NL & (len(arguments.head) ? arguments.head & NL : ""));
    for (var line in arguments.lines) writeOutput(line & NL);
    writeOutput("CHECK-END" & NL);
}
function check() {
    var body = getHttpRequestData().content;
    if (isBinary(body)) body = charsetEncode(body, "utf-8");
    var sections = {};
    var seen = [];
    var series = "";
    for (var block in blocks(body)) {
        var head = words(block.head);
        if (arrayLen(head) < 3) continue;
        var key = head[arrayLen(head) - 1] & " " & head[arrayLen(head)];
        var reduced = reduce(block.body);
        add(sections, seen, key, reduced.text);
        if (len(reduced.engine) && !len(series)) {
            var parts = listToArray(reduced.engine, ".", true);
            series = parts[1] & (arrayLen(parts) > 1 ? "." & parts[2] : "");
        }
    }
    if (!arrayLen(seen)) return answer(1, ["execprobe check: no answer read"]);
    if (!len(series)) return answer(1, ["execprobe check: no answer says which engine it is"]);
    if (!reFind("^[0-9]+\.[0-9]+$", series)) return answer(1, ["execprobe check: not an engine version: " & series]);
    var name = "expected-" & series & ".txt";
    var file = here & name;
    var known = {};
    var knownSeen = [];
    if (fileExists(file)) {
        var text = replace(fileRead(file, "utf-8"), chr(13) & chr(10), chr(10), "all");
        for (var block in blocks(text)) {
            var head = words(block.head);
            add(known, knownSeen, head[1] & " " & head[2], reReplace(block.body, chr(10) & "+$", ""));
        }
    }
    if ((url.record ?: "") == "1") {
        for (var key in seen) add(known, knownSeen, key, sections[key]);
        var content = [];
        for (var key in ordered(known, knownSeen)) {
            arrayAppend(content, "== " & key);
            arrayAppend(content, known[key]);
        }
        return answer(0, content, "CHECK-FILE " & name & " " & arrayLen(seen));
    }
    if (!fileExists(file)) return answer(0, ["NOEXPECT: no " & name & ": the answers of Lucee " & series & " are not checked"]);
    var out = [];
    var bad = 0;
    for (var key in ordered(sections, seen)) {
        if (!structKeyExists(known, key)) {
            arrayAppend(out, "FAIL: " & key & ": no expected section");
            bad = 1;
        } else if (compare(known[key], sections[key]) != 0) {
            arrayAppend(out, "FAIL: " & key & " differs from " & name & " (< expected, > actual)");
            var old = parsed(known[key]);
            var now = parsed(sections[key]);
            if (old.ok && now.ok) walk(old.data ?: nullValue(), now.data ?: nullValue(), "", out);
            else {
                arrayAppend(out, "  expected: " & known[key]);
                arrayAppend(out, "  got:      " & sections[key]);
            }
            bad = 1;
        } else {
            arrayAppend(out, "PASS: " & key & " (Lucee " & series & ")");
        }
    }
    return answer(bad, out);
}
check();
</cfscript>
