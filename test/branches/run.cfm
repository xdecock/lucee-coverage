<cfscript>
// Runs the fixtures with the recorder on, then lists the decisions the finder sees in each of them (see run.sh).
header name="Content-Type" value="text/plain";
root = expandPath("/");
coverage = new luceecoverage.Coverage(root = root, mapping = "/fixture", source = "src");
coverage.begin();
c = new fixture.Calc();  c.sign(5); c.sign(5); c.sign(-3);
m = new fixture.Mix();   m.run("a", 2); m.run("b", 3); m.run("a", 1);
e = new fixture.Edge();  e.run(1); e.run(7);
savecontent variable="ignored" {
    url.n = 1; include "/fixture/tags.cfm";
    url.n = 3; include "/fixture/tags.cfm";
    include "/fixture/edge.cfm";
}
createObject("java", "io.github.xdecock.luceecoverage.Coverage").stop();
measured = coverage.measure();
if (listFindNoCase("report,plain", url.mode ?: "")) {
    // The reports with branch figures (mode report) or without (plain: they must be what they were before branches existed).
    // The timestamp and the folder of this checkout are masked.
    out = getTempDirectory() & "branches-" & createUUID();
    // The order of the classes in cobertura.xml is the order of the files: by name, not the one of the file system.
    measured.files = measured.files.sort(function(a, b) { return compare(a.file, b.file); });
    unanalysed = url.mode == "report" ? coverage.analyzeBranches(measured.files) : [];
    coverage.write(measured.files, measured.skipped, out, true, false, unanalysed);
    for (name in ["cobertura.xml", "summary.txt", "index.html"]) {
        text = fileRead(out & "/" & name);
        text = reReplace(text, 'timestamp="[0-9]+"', 'timestamp="T"');
        text = reReplace(text, "<source>[^<]*</source>", "<source>ROOT</source>");
        writeOutput("=== " & name & chr(10) & reReplace(text, "(</tr>)", "\1" & chr(10), "all") & chr(10));
    }
    directoryDelete(out, true);
    abort;
}
finder = new luceecoverage.Decisions();
counter = new luceecoverage.Branches();
for (file in measured.files.sort(function(a, b) { return compare(a.file, b.file); })) {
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
for (s in measured.skipped) writeOutput("SKIPPED " & s.file & ": " & s.reason & chr(10));
</cfscript>
