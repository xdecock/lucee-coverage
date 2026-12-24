<cfscript>
// The check of the offsets on a corpus of sources (a folder, ?i=<n>&src=<folder under /corpus/<n>>): every file is loaded (not run), analysed by the engine
// (the agent without "expressions": the decisions of the statements), and for every span and condition of every decision the text sliced from the
// source by the offsets must be the text under line:column (offsetcheck.cfm). One line per file, with the SHA-256 of all its offsets (kind, line, and
// line, column and offset of every span and condition; &dump=<file> lists its rows), then a TOTAL line with the SHA-256 of the lot: offsets-corpus.sh compares them with a reference engine.
header name="Content-Type" value="text/plain; charset=utf-8";
setting requestTimeout=900;
include "/checks/offsetcheck.cfm";
root = createObject("java", "java.io.File").init("/corpus/" & val(url.i ?: 0) & "/").getCanonicalPath().replace("\", "/") & "/";
source = url.src ?: "src";
cov = new luceecoverage.Coverage(root = root, mapping = "/corpusmap", source = source);
caps = cov.capabilities();
function words(a) { return arrayToList(a ?: [], ","); }
// what the engine declares, for the comparison of the files that differ (offsets-corpus.sh: a difference is explained by these words, never by a version)
writeOutput("ENGINE limits=" & words(caps.limits ?: []) & " quirks=" & words(caps.quirks ?: []) & " astQuirks=" & words(caps.astQuirks ?: []) & chr(10));
if (caps.recorder != "ok") { writeOutput("TOTAL recorder=" & caps.recorder & chr(10)); abort; }
cov.begin();
createObject("java", "io.github.xdecock.luceecoverage.Coverage").stop();
measured = cov.measure();
files = measured.files;
files.sort(function(a, b) { return compare(a.file, b.file); });
function point(p) { return p.line & ":" & p.column & "@" & p.offset; }
function range(r) { return point(r.from) & "-" & point(r.to); }
all = [];
total = {"files": 0, "decisions": 0, "spans": 0, "conditions": 0, "points": 0, "problems": 0};
for (f in files) {
    decisions = cov.branches(f.path);
    rows = [];
    for (d in decisions) {
        row = d.kind & " " & d.line;
        for (s in d.spans ?: []) row &= " s" & range(s);
        if (structKeyExists(d, "condition")) row &= " c" & range(d.condition);
        rows.append(row);
    }
    rows.sort("text");
    text = arrayToList(rows, chr(10));
    found = offsetProblems(f.path, decisions);
    unmeasured = arrayLen(cov.getBranchesNotMeasured(f.path));
    total.files++; total.decisions += arrayLen(decisions); total.spans += found.spans; total.conditions += found.conditions; total.points += found.points; total.problems += arrayLen(found.problems);
    if ((url.dump ?: "") == f.file) { writeOutput("ROWS " & f.file & chr(10) & text & chr(10)); for (n in cov.getBranchesNotMeasured(f.path)) writeOutput("NOT-MEASURED line " & n.line & " " & n.reason & chr(10)); } // a file that differs between two engines: diff the rows
    all.append(f.file & chr(10) & text);
    writeOutput("== " & f.file & " decisions=" & arrayLen(decisions) & " spans=" & found.spans & " conditions=" & found.conditions & " problems=" & arrayLen(found.problems) & " notMeasured=" & unmeasured & " sha256=" & lcase(hash(text, "SHA-256")) & chr(10));
    for (row in rows) writeOutput("R " & row & chr(10)); // the rows of the file (sorted), to tell why two engines differ
    for (problem in found.problems) writeOutput("PROBLEM " & f.file & ": " & left(problem, 300) & chr(10));
}
writeOutput("TOTAL offsets=" & caps.offsets & " files=" & total.files & " skipped=" & arrayLen(measured.skipped) & " decisions=" & total.decisions & " spans=" & total.spans & " conditions=" & total.conditions & " points=" & total.points & " problems=" & total.problems & " sha256=" & lcase(hash(arrayToList(all, chr(10)), "SHA-256")) & chr(10));
for (s in measured.skipped) writeOutput("SKIPPED " & s.file & ": " & left(s.reason, 120) & chr(10));
</cfscript>
