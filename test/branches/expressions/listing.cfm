<cfscript>
// Lists, for the files of "files" analysed by analyzeBranches, the decisions inside expressions (see run.cfm).
kinds = "ternary,and,or,elvis";
// the order of the folder is the one of the file system
files.sort(function(a, b) { return compare(a.file, b.file); });
for (file in files) {
    writeOutput("== " & file.file & chr(10));
    for (decision in file.branches ?: []) {
        if (!listFind(kinds, decision.kind)) continue;
        parts = [];
        for (arm in decision.arms) parts.append(arm.label & "=" & arm.hits);
        writeOutput(decision.kind & " line " & decision.line & " reached=" & decision.reached & " " & arrayToList(parts, " ") & chr(10));
    }
    if (structKeyExists(file, "expressionLinesNotMeasured")) writeOutput("statements not measured: " & file.expressionLinesNotMeasured & chr(10));
    for (u in file.expressionUnmeasured ?: []) writeOutput("  line " & u.line & ": " & u.expected & " jumps expected, " & u.actual & " found" & (structKeyExists(u, "reason") ? " (" & u.reason & ")" : "") & chr(10));
}
</cfscript>