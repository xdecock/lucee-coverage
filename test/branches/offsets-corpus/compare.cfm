<cfscript>
// The comparison of the offsets of a corpus between engines (offsets-corpus.sh asks for it, on a Lucee 7.1):
//   compare.cfm?exports=<dir>&ref=<tag>&modes=<mode ...>&roots=<label=sourceroot,...>&tags=<tag ...>
// Each export <dir>/<tag>.<mode>.<label>.txt has an ENGINE line (the limits, quirks and astQuirks the engine declares), per file a header with the SHA-256 of its rows and
// the rows (R lines), then TOTAL. A file whose header is the reference's is done (the SHA fast path). For one that differs, the rows are diffed and each differing row
// is classified, in this order, only from what the two engines declare, never from a version:
//   ternary-spans              a ternary row without spans or condition, the engine of that row declares limit ternary-spans, the other engine has the same ternary with its spans
//   ast-do-while-without-start the two rows are the same but for the line, the engines' astQuirks disagree on ast-do-while-without-start, and in the source one line is the do and the other the while
//   not-measured               what is left, in a file the engine lists as not measured (or could not load): the engine's compiled code does not let the model match its jumps
// anything else is a failure naming the file, the row and both engines. A declared word that was never the reason of a difference is a WARN.
// Answers the lines of the report, then "COMPARE-EXIT <status>"; without that last line (an error) the script fails.
// File names and rows are kept in Java maps: a CFML struct would take E1.cfc and e1.cfc for one.
setting requestTimeout=600;
header name="Content-Type" value="text/plain; charset=utf-8";
NL = chr(10);
HEAD = createObject("java", "java.util.regex.Pattern").compile("^== (\S+) decisions=(\d+) spans=(\d+) conditions=(\d+) problems=(\d+) notMeasured=(\d+) sha256=(\w+)$");

function emit(required string line) { writeOutput(arguments.line & NL); }
function map() { return createObject("java", "java.util.LinkedHashMap").init(); }
function pad(required string s, required numeric n) { return arguments.s & repeatString(" ", max(0, arguments.n - len(arguments.s))); }
function column(required string label, required string mode, required string t) { return pad(arguments.label, 11) & " " & pad(arguments.mode, 11) & " " & pad(arguments.t, 5); }
function readText(required string path) {
    var text = charsetEncode(fileReadBinary(arguments.path), "utf-8");
    return replace(replace(text, chr(13) & NL, NL, "all"), chr(13), NL, "all");
}
function has(required array a, required string word) { return arrayFind(arguments.a, arguments.word) > 0; }

function load(required string t, required string mode, required string label) {
    var path = url.exports & "/" & arguments.t & "." & arguments.mode & "." & arguments.label & ".txt";
    if (!fileExists(path)) { // nothing to compare without it: stop here, failed
        emit("FAIL " & arguments.label & " " & arguments.mode & " " & arguments.t & ": no export " & path);
        emit("COMPARE-EXIT 1");
        abort;
    }
    var text = readText(path);
    var out = {"files": map(), "rows": map(), "total": "", "extra": [], "engine": {"limits": [], "quirks": [], "astQuirks": []}};
    var cur = "";
    for (var line in listToArray(text, NL, true)) {
        var m = HEAD.matcher(line);
        if (m.matches()) {
            cur = m.group(1);
            out.files.put(cur, [m.group(2), m.group(3), m.group(4), m.group(5), m.group(6), m.group(7)]);
            out.rows.put(cur, []);
        } else if (left(line, 2) == "R " && len(cur)) {
            var rows = out.rows.get(cur);
            arrayAppend(rows, mid(line, 3, len(line)));
            out.rows.put(cur, rows);
        } else if (compare(left(line, 7), "ENGINE ") == 0) {
            for (var word in listToArray(line, " ")) {
                if (find("=", word)) out.engine[listFirst(word, "=")] = listToArray(listRest(word, "="), ",");
            }
        } else if (compare(left(line, 6), "TOTAL ") == 0) out.total = line;
        else if (compare(left(line, 8), "PROBLEM ") == 0 || compare(left(line, 8), "SKIPPED ") == 0) arrayAppend(out.extra, line);
    }
    if (!find("files=", out.total)) {
        emit("FAIL " & arguments.label & " " & arguments.mode & " " & arguments.t & ": no answer: " & replace(left(text, 300), NL, " ", "all"));
        out.failed = true;
    }
    return out;
}

// a row: kind, line, spans and condition
function parts(required string row) {
    var t = listToArray(arguments.row, " ", true);
    var rest = [];
    for (var i = 3; i <= arrayLen(t); i++) arrayAppend(rest, t[i]);
    return {"kind": t[1], "line": t[2], "rest": arrayToList(rest, " ")};
}
function delined(required string row) { var p = parts(arguments.row); return p.kind & " " & p.rest; }

function sourceLine(required struct roots, required string label, required string f, required string n) {
    try {
        var path = left(arguments.f, 1) == "/" ? arguments.f : arguments.roots[arguments.label] & "/" & arguments.f;
        return listToArray(readText(path), NL, true)[val(arguments.n)];
    } catch (any e) {
        return "";
    }
}

// the rows of a that b does not have (with their number of times), the same rows together
function minus(required array a, required array b) {
    var count = map();
    for (var row in arguments.a) count.put(row, (count.containsKey(row) ? count.get(row) : 0) + 1);
    for (var row in arguments.b) if (count.containsKey(row)) count.put(row, count.get(row) - 1);
    var out = [];
    for (var row in count.keySet().toArray()) for (var i = 1; i <= count.get(row); i++) arrayAppend(out, row);
    return out;
}
function dropOne(required array a, required string row) {
    for (var i = 1; i <= arrayLen(arguments.a); i++) {
        if (compare(arguments.a[i], arguments.row) == 0) {
            var out = duplicate(arguments.a);
            arrayDeleteAt(out, i);
            return out;
        }
    }
    return arguments.a;
}

// -> the reasons used (word -> times) and the rows nobody explains: [[engine, row]]
function classify(required struct roots, required string label, required string f, required string t, required string ref, required struct dt, required struct dr) {
    var a = arguments.dt.rows.containsKey(arguments.f) ? arguments.dt.rows.get(arguments.f) : [];
    var b = arguments.dr.rows.containsKey(arguments.f) ? arguments.dr.rows.get(arguments.f) : [];
    var only = [minus(a, b), minus(b, a)];
    var owners = [arguments.dt, arguments.dr];
    var used = {};
    for (var side = 1; side <= 2; side++) { // a ternary row of the engine that declares ternary-spans is bare
        if (!has(owners[side].engine.limits, "ternary-spans")) continue;
        var other = 3 - side;
        for (var r in duplicate(only[side])) {
            var p = parts(r);
            if (p.kind != "ternary" || len(p.rest)) continue;
            var full = "";
            for (var x in only[other]) {
                var q = parts(x);
                if (q.kind == "ternary" && compare(q.line, p.line) == 0 && len(q.rest)) { full = x; break; }
            }
            if (len(full)) {
                only[side] = dropOne(only[side], r);
                only[other] = dropOne(only[other], full);
                used["ternary-spans"] = (used["ternary-spans"] ?: 0) + 1;
            }
        }
    }
    if (has(arguments.dt.engine.astQuirks, "ast-do-while-without-start") != has(arguments.dr.engine.astQuirks, "ast-do-while-without-start")) {
        for (var r in duplicate(only[1])) {
            var p = parts(r);
            var twin = "";
            for (var x in only[2]) {
                if (compare(delined(x), delined(r)) == 0 && compare(parts(x).line, p.line) != 0) { twin = x; break; }
            }
            if (!len(twin)) continue;
            var first = sourceLine(arguments.roots, arguments.label, arguments.f, p.line);
            var second = sourceLine(arguments.roots, arguments.label, arguments.f, parts(twin).line);
            var isDo = "\bdo\b";
            var isWhile = "^\s*\}?\s*while\s*\(";
            if ((reFind(isDo, first) && reFind(isWhile, second)) || (reFind(isWhile, first) && reFind(isDo, second))) {
                only[1] = dropOne(only[1], r);
                only[2] = dropOne(only[2], twin);
                used["ast-do-while-without-start"] = (used["ast-do-while-without-start"] ?: 0) + 1;
            }
        }
    }
    var leftover = [];
    for (var r in only[1]) arrayAppend(leftover, [arguments.t, r]);
    for (var r in only[2]) arrayAppend(leftover, [arguments.ref, r]);
    return {"used": used, "left": leftover};
}

// the counts and the hash of a file, not what the engine lists as not measured (the fifth)
function key(required map, required string f) {
    if (!arguments.map.containsKey(arguments.f)) return "";
    var v = arguments.map.get(arguments.f);
    return v[1] & " " & v[2] & " " & v[3] & " " & v[4] & " " & v[6];
}
function sortedCopy(required array a) { var out = duplicate(arguments.a); arraySort(out, "text"); return out; }

function run() {
    var ref = url.ref;
    var modes = listToArray(url.modes, " ");
    var tags = listToArray(url.tags, " ");
    var roots = {};
    var labels = [];
    for (var pair in listToArray(url.roots, ",")) {
        roots[listFirst(pair, "=")] = listRest(pair, "=");
        arrayAppend(labels, listFirst(pair, "="));
    }
    var bad = 0;
    var usedAll = {};
    var declared = {};
    for (var t in tags) { usedAll[t] = []; declared[t] = []; }
    for (var label in labels) {
        for (var mode in modes) {
            var data = {};
            var unanswered = false;
            for (var t in tags) {
                data[t] = load(t, mode, label);
                if (data[t].failed ?: false) unanswered = true;
            }
            if (unanswered) { bad = 1; continue; }
            var dr = data[ref];
            for (var t in tags) {
                var dt = data[t];
                var files = dt.files;
                var rfiles = dr.files;
                var total = dt.total;
                var problems = [];
                var skipped = [];
                var skippedLines = [];
                for (var e in dt.extra) {
                    if (left(e, 7) == "PROBLEM") arrayAppend(problems, e);
                    else {
                        arrayAppend(skippedLines, e);
                        arrayAppend(skipped, reReplace(listGetAt(e, 2, " "), ":+$", ""));
                    }
                }
                var all = map();
                for (var f in files.keySet().toArray()) all.put(f, true);
                for (var f in rfiles.keySet().toArray()) all.put(f, true);
                var names = [];
                for (var f in all.keySet().toArray()) arrayAppend(names, f);
                var different = [];
                for (var f in sortedCopy(names)) if (compare(key(files, f), key(rfiles, f)) != 0) arrayAppend(different, f);
                emit(column(label, mode, t) & " " & replace(total, "TOTAL ", "", "all"));
                for (var i = 1; i <= min(20, arrayLen(problems)); i++) emit("  " & problems[i]);
                if (arrayLen(problems) || find("files=0 ", total)) bad = 1;
                if (compare(t, ref) == 0) continue;
                // the words this comparison can use as a reason: declared by one of the two engines (ternary-spans) or disagreed on (ast-do-while-without-start)
                if ((has(dt.engine.limits, "ternary-spans") || has(dr.engine.limits, "ternary-spans")) && !has(declared[t], "ternary-spans")) arrayAppend(declared[t], "ternary-spans");
                if (has(dt.engine.astQuirks, "ast-do-while-without-start") != has(dr.engine.astQuirks, "ast-do-while-without-start") && !has(declared[t], "ast-do-while-without-start")) {
                    arrayAppend(declared[t], "ast-do-while-without-start");
                }
                var explained = [];
                var failures = [];
                for (var f in different) {
                    if (has(skipped, f) && !files.containsKey(f)) {
                        arrayAppend(explained, {"file": f, "why": "not-measured: the engine could not load it"});
                        continue;
                    }
                    if (!files.containsKey(f) || !rfiles.containsKey(f)) {
                        arrayAppend(failures, {"file": f, "left": [[files.containsKey(f) ? ref : t, "no answer"]]});
                        continue;
                    }
                    var found = classify(roots, label, f, t, ref, dt, dr);
                    var reasons = [];
                    for (var w in sortedCopy(structKeyArray(found.used))) {
                        arrayAppend(usedAll[t], lCase(w));
                        arrayAppend(reasons, lCase(w) & " x" & found.used[w]);
                    }
                    var notMeasured = val(files.get(f)[5]) > 0;
                    if (arrayLen(found.left) && !notMeasured) arrayAppend(failures, {"file": f, "left": found.left});
                    else {
                        if (arrayLen(found.left)) arrayAppend(reasons, "not-measured");
                        arrayAppend(explained, {"file": f, "why": arrayToList(reasons, ", ")});
                    }
                }
                if (!arrayLen(different)) {
                    emit(column(label, mode, t) & " the offsets of all " & files.size() & " files hash like the " & ref & " ones");
                } else if (!arrayLen(failures)) {
                    emit(column(label, mode, t) & " the offsets of " & (files.size() - arrayLen(explained)) & " files hash like the " & ref & " ones; " & arrayLen(explained)
                        & " files differ, and each is explained by what the engines declare");
                }
                for (var i = 1; i <= min(60, arrayLen(explained)); i++) emit("  explained " & explained[i].file & " (" & explained[i].why & ")");
                for (var i = 1; i <= min(40, arrayLen(failures)); i++) {
                    emit("  DIFFERENT " & failures[i].file & ": Lucee " & t & " vs " & ref & ", a row nothing the engines declare explains:");
                    for (var j = 1; j <= min(6, arrayLen(failures[i].left)); j++) emit("      only in Lucee " & failures[i].left[j][1] & ": " & failures[i].left[j][2]);
                }
                if (arrayLen(failures)) bad = 1;
                for (var i = 1; i <= min(10, arrayLen(skippedLines)); i++) emit("  " & skippedLines[i]);
            }
        }
    }
    for (var t in tags) {
        if (compare(t, ref) == 0) continue;
        for (var w in sortedCopy(declared[t])) {
            if (!has(usedAll[t], w)) emit("WARN Lucee " & t & " declares " & w & " (against " & ref & ") and no file of the corpora differed because of it: the word, or the corpus, is stale");
        }
    }
    return bad;
}
status = run();
writeOutput("COMPARE-EXIT " & status & NL);
</cfscript>
