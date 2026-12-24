<cfscript>
// What Coverage.cfc answers for one file (capabilities, lines, branches, getBranchesNotMeasured), without report() or measure() having
// run first, or after them (url.after): the same answers. Listed in expected-api.txt.
header name="Content-Type" value="text/plain; charset=utf-8";
include "record.cfm";
java = createObject("java", "io.github.xdecock.luceecoverage.Coverage");
java.stop();
if ((url.after ?: "") == "measure") {
    measured = cov.measure();
    cov.analyzeBranches(measured.files);
}
root = getDirectoryFromPath(getCurrentTemplatePath());
caps = cov.capabilities();
writeOutput("capabilities apiVersion=" & caps.apiVersion & " branches=" & caps.branches & " expressions=" & caps.expressions & " spans=" & caps.spans & " exactCounts=" & caps.exactCounts & " pseudoConstructorLogged=" & caps.pseudoConstructorLogged & " partialLines=" & caps.partialLines & " offsets=" & caps.offsets & chr(10));
// the version string differs per engine: only its stable forms are listed
writeOutput("capabilities lucee=" & (len(caps.lucee) ? "set" : "empty") & " analysis=" & caps.analysis & " version=" & (len(caps.version) && caps.version != "unknown" ? "set" : "missing") & " expressionsReason=[" & caps.expressionsReason & "] limits=[" & arrayToList(caps.limits) & "]" & chr(10));
function show(label, path) {
    writeOutput("== " & label & chr(10));
    try {
        var hits = cov.lines(path);
        var keys = structKeyArray(hits).sort("numeric");
        var parts = [];
        for (var k in keys) parts.append(k & "=" & hits[k]);
        writeOutput("lines " & arrayToList(parts, " ") & chr(10));
    } catch (lucee.coverage.page e) {
        writeOutput("lines: " & e.type & chr(10));
    }
    var lineKeys = {};
    try { lineKeys = cov.lines(path); } catch (any e) { }
    for (var d in cov.branches(path)) {
        // a decision is on an executable line: lines() has its key (a consumer looks the line of a decision up in it)
        if (!structKeyExists(lineKeys, toString(d.line))) writeOutput("DECISION ON A LINE THAT IS NOT IN lines(): " & d.kind & " line " & d.line & chr(10));
        var arms = [];
        for (var arm in d.arms) arms.append(arm.label & ":" & arm.hits);
        writeOutput(d.kind & " line " & d.line & " reached=" & d.reached & " " & arrayToList(arms, ",") & " spans=" & arrayLen(d.spans) & chr(10));
    }
    for (var p in cov.partialLines(path)) writeOutput("partial line " & p.line & " " & p.reason & " statements=" & p.statements & " notRun=" & p.notRun & chr(10));
    for (var n in cov.getBranchesNotMeasured(path)) writeOutput("not measured: line " & n.line & " " & n.reason & chr(10));
}
for (name in ["Hard.cfc", "Fin.cfc", "Idle.cfc", "Iface.cfc", "Empty.cfc", "Pseudo.cfc", "PseudoExpr.cfc", "Unlogged.cfc", "Multi.cfc", "Hollow.cfc", "TagEmpty.cfc", "One.cfc", "hard.cfm", "str.cfm", "DoWhile.cfc", "Broken.cfc", "Nothing.cfc"]) {
    show(name, root & "src/" & name);
}
show("outside the source folder", root & "Application.cfc");
// a changed source: what was analysed from it is not valid any more
stalePath = getTempDirectory() & "expressions-stale/src/Stale.cfc";
fileWrite(stalePath, "component { function f(a) { return a ? 1 : 2; } }");
stale = new luceecoverage.Coverage(root = getTempDirectory() & "expressions-stale", mapping = "/stale", source = "src");
stale.begin();
new stale.Stale().f(true);
java.stop();
writeOutput("== a source edited after the capture" & chr(10));
writeOutput("before: " & arrayLen(stale.branches(stalePath)) & " decisions" & chr(10));
fileWrite(stalePath, "component { function f(a) { return a ? 1 : 2; } } // edited");
writeOutput("after: " & arrayLen(stale.branches(stalePath)) & " decisions, " & arrayLen(stale.getBranchesNotMeasured(stalePath)) & " not measured" & chr(10));
// a new capture drops what was analysed
java.start();
writeOutput("== a new capture" & chr(10));
total = 0;
for (v in cov.lines(root & "src/Hard.cfc")) total += cov.lines(root & "src/Hard.cfc")[v];
writeOutput("hits of Hard.cfc: " & total & chr(10));
java.stop();
</cfscript>
