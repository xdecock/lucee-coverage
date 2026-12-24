<cfscript>
// The branches of the statements of the fixtures (test/branches/src and statements/src), as the API of Coverage.cfc answers them (capabilities,
// lines, branches, getBranchesNotMeasured), on any engine from Lucee 5.3 on: the agent runs without "expressions" and the listing must be the same
// on every engine, whether the statements are parsed by astFromPath (7.0.0.296+) or by the engine's compiler (before). See statements.sh.
header name="Content-Type" value="text/plain; charset=utf-8";
function canonical(path) {
    return createObject("java", "java.io.File").init(path).getCanonicalPath().replace("\", "/") & "/";
}
here = getDirectoryFromPath(getCurrentTemplatePath());
roots = [
    {"root": canonical(here & ".."), "mapping": "/fixture"},
    {"root": canonical(here), "mapping": "/extra"}
];
for (r in roots) r.cov = new luceecoverage.Coverage(root = r.root, mapping = r.mapping, source = "src");
caps = roots[1].cov.capabilities();
if (caps.recorder == "blocked") {
    // the agent cannot run on this engine (Lucee 7.0.0.395 to 7.0.2.97): begin() must say so, with its own error type, and capabilities() too
    try { roots[1].cov.begin(); writeOutput("begin: no error" & chr(10)); } catch (any e) { writeOutput("begin: " & e.type & chr(10)); }
    writeOutput(serializeJSON(caps));
    abort;
}
roots[1].cov.begin();
c = new fixture.Calc();  c.sign(5); c.sign(5); c.sign(-3);
m = new fixture.Mix();   m.run("a", 2); m.run("b", 3); m.run("a", 1);
e = new fixture.Edge();  e.run(1); e.run(7);
d = new fixture.DoWhile(); d.count(1); d.count(3); d.maybe(false);
g = new extra.Engine();  g.run(1); g.run(3);
// the statements outside the functions of a component (the pseudo-constructor): 3 instances of each, with request.pseudoMode 1, 2, 2
for (mode in [1, 2, 2]) {
    request.pseudoMode = mode;
    savecontent variable="ignored" { new extra.PseudoScript(); new extra.PseudoTag(); new extra.PseudoChild(); new extra.PseudoOnly(); } // a tag component writes its whitespace
}
savecontent variable="ignored" {
    url.n = 1; include "/fixture/tags.cfm";
    url.n = 3; include "/fixture/tags.cfm";
    include "/fixture/edge.cfm";
}
createObject("java", "io.github.xdecock.luceecoverage.Coverage").stop();
if (url.keyExists("capabilities")) {
    // what differs per engine: not part of the common listing (statements.sh checks it)
    writeOutput(serializeJSON(roots[1].cov.capabilities()));
    abort;
}
for (r in roots) {
    for (path in directoryList(r.root & "src", true, "path", "*.cfc|*.cfm").sort("text")) {
        path = replace(path, "\", "/", "all");
        writeOutput("== " & replace(path, r.root, "") & chr(10));
        // the lines of the engine's own line coverage differ a little from one engine to the next (a do { line): only the lines of the decisions are listed
        hits = r.cov.lines(path);
        decisions = r.cov.branches(path);
        for (d in decisions) {
            arms = [];
            for (arm in d.arms) arms.append(arm.label & ":" & arm.hits);
            writeOutput(d.kind & " line " & d.line & " reached=" & d.reached & " " & arrayToList(arms, ",") & " covered " & d.covered & "/" & d.total & (structKeyExists(hits, d.line) ? "" : " NOT-A-LINE") & chr(10));
        }
        if (listFirst(getFileFromPath(path), ".") contains "Pseudo") {
            // the lines of the pseudo-constructor files are listed: a statement outside the functions is logged (and counted once per instance)
            parts = [];
            for (k in structKeyArray(hits).sort("numeric")) parts.append(k & "=" & hits[k]);
            writeOutput("lines " & arrayToList(parts, " ") & chr(10));
        }
        for (n in r.cov.getBranchesNotMeasured(path)) writeOutput("not measured: line " & n.line & " " & n.reason & chr(10));
    }
}
</cfscript>
