<cfscript>
// Records UTF-16 sources (run.sh writes them from utf16/Subject.cfc) with the agent's =expressions: the lines that ran and the arms of each branch.
setting showDebugOutput = false;
header name="Content-Type" value="text/plain; charset=utf-8";
root = getDirectoryFromPath(getCurrentTemplatePath());
names = directoryList(root & "src", false, "name", "*.cfc").map(function(file) { return listFirst(file, "."); }).sort("text");
coverage = new luceecoverage.Coverage(root = root, mapping = "/fixture", source = "src", level = "full");
coverage.begin();
for (name in names) {
    subject = createObject("component", "fixture." & name);
    subject.f(true, false);
    subject.g();
}
coverage.report(url.out, true);
include "dump.cfm";
writeDecisions(coverage, url.out);
for (name in names) {
    path = root & "src/" & name & ".cfc";
    lines = coverage.lines(path);
    numbers = structKeyArray(lines).sort("numeric");
    writeOutput(name & ":" & numbers.map(function(n) { return " " & n & "=" & lines[n]; }).toList("") & chr(10));
    for (d in coverage.branches(path)) {
        writeOutput(name & " " & d.line & " " & d.kind & ": " & d.arms.map(function(arm) { return arm.hits; }).toList() & chr(10));
    }
    writeOutput(name & " not measured: " & arrayLen(coverage.getBranchesNotMeasured(path)) & chr(10));
}
</cfscript>
