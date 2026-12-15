<cfscript>
// Lists the decisions of each file of "files" (file, path, offsets) and how often each arm ran.
finder = new luceecoverage.Decisions();
counter = new luceecoverage.Branches();
for (file in files.sort(function(a, b) { return compare(a.file, b.file); })) {
    writeOutput("== " & file.file & chr(10));
    decisions = finder.find(file.path, file.offsets);
    counted = counter.count(decisions, file.offsets);
    for (i = 1; i <= arrayLen(decisions); i++) {
        d = decisions[i];
        arms = [];
        for (a in d.arms) arms.append(a.label & "@" & (a.offset ?: "-") & (a.implicit ? "(implicit)" : ""));
        writeOutput(d.kind & " line " & d.line & " offset=" & (d.offset ?: "-") & " parent=" & d.parent & " " & arms.toList(" | ") & chr(10));
        n = counted[i];
        hits = [];
        for (a in n.arms) hits.append(a.label & "=" & (a.measurable ? a.hits : "n/a"));
        writeOutput("  reached=" & (n.reached >= 0 ? n.reached : "n/a") & " " & hits.toList(" ") & " covered " & n.covered & "/" & n.total & chr(10));
    }
}
</cfscript>
