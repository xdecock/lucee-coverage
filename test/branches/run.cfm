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
finder = new luceecoverage.Decisions();
for (file in measured.files.sort(function(a, b) { return compare(a.file, b.file); })) {
    writeOutput("== " & file.file & chr(10));
    for (d in finder.find(file.path, file.offsets)) {
        arms = [];
        for (a in d.arms) arms.append(a.label & "@" & (a.offset ?: "-") & (a.implicit ? "(implicit)" : ""));
        writeOutput(d.kind & " line " & d.line & " offset=" & (d.offset ?: "-") & " parent=" & d.parent & " " & arms.toList(" | ") & chr(10));
    }
}
for (s in measured.skipped) writeOutput("SKIPPED " & s.file & ": " & s.reason & chr(10));
</cfscript>
