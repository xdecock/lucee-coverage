<cfscript>
// Records the fixtures on any engine of the matrix and answers with offsets.json (see engines.sh).
header name="Content-Type" value="text/plain";
coverage = new luceecoverage.Coverage(root = expandPath("/"), mapping = "/fixture", source = "src");
coverage.begin();
c = new fixture.Calc();  c.sign(5); c.sign(5); c.sign(-3);
m = new fixture.Mix();   m.run("a", 2); m.run("b", 3); m.run("a", 1);
e = new fixture.Edge();  e.run(1); e.run(7);
ei = new fixture.ElseIf(); for (n in [1, 2, 3, 4, 5, 6, 7, 8, 9]) { ei.run(n); } ei.run(2); ei.run(3); ei.plain(2); ei.plain(5);
d = new fixture.DoWhile(); d.count(1); d.count(3); d.maybe(false);
savecontent variable="ignored" {
    url.n = 1; include "/fixture/tags.cfm";
    url.n = 3; include "/fixture/tags.cfm";
    include "/fixture/edge.cfm";
}
out = getTempDirectory() & "branches-" & createUUID();
coverage.report(out, true);
writeOutput(fileRead(out & "/offsets.json"));
</cfscript>
