<cfscript>
// The calls that record the fixtures: run.cfm (expected.txt) and export.cfm (engines.sh, which must give the same listing) include this one,
// so that a fixture added to the expected files cannot be run by one and forgotten by the other.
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
</cfscript>