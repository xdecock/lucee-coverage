<cfscript>
// Runs the fixtures with known arguments and lists the branches inside expressions that the agent's jump counts give.
header name="Content-Type" value="text/plain";
if (url.keyExists("limits")) {
    // what the engine cannot do (capabilities().limits): expressions.sh picks the expected listing with it
    writeOutput(serializeJSON(new luceecoverage.Coverage(root = getDirectoryFromPath(getCurrentTemplatePath()), mapping = "/fixture", source = "src").capabilities().limits));
    abort;
}
include "record.cfm";
measured = cov.measure();
cov.analyzeBranches(measured.files);
kinds = "ternary,and,or,elvis";
// the order of the folder is the one of the file system
measured.files.sort(function(a, b) { return compare(a.file, b.file); });
for (file in measured.files) {
    writeOutput("== " & file.file & chr(10));
    for (decision in file.branches ?: []) {
        if (!listFind(kinds, decision.kind)) continue;
        parts = [];
        for (arm in decision.arms) parts.append(arm.label & "=" & arm.hits);
        writeOutput(decision.kind & " line " & decision.line & " reached=" & decision.reached & " " & arrayToList(parts, " ") & chr(10));
    }
    if (structKeyExists(file, "expressionLinesNotMeasured")) writeOutput("statements not measured: " & file.expressionLinesNotMeasured & chr(10));
    for (u in file.expressionUnmeasured ?: []) writeOutput("  line " & u.line & ": " & u.expected & " jumps expected, " & u.actual & " found" & chr(10));
}
</cfscript>
