<cfscript>
// One JSON line for engines-70x.sh: what the agent says and records on this engine. It runs Calc.cfc of the fixtures (sign(5), sign(5), sign(-3)) and
// answers capabilities(), the hits of its lines and the decisions of branches(); the script holds the rules for each build.
header name="Content-Type" value="text/plain; charset=utf-8";
root = createObject("java", "java.io.File").init(getDirectoryFromPath(getCurrentTemplatePath()) & "..").getCanonicalPath().replace("\", "/") & "/";
cov = new luceecoverage.Coverage(root = root, mapping = "/fixture", source = "src");
caps = cov.capabilities();
out = {}; out["lucee"] = server.lucee.version; out["capabilities"] = caps; out["begin"] = "ok";
try {
    cov.begin();
} catch (any e) {
    out["begin"] = e.type & ": " & e.message;
    writeOutput(serializeJSON(out));
    abort;
}
c = new fixture.Calc(); c.sign(5); c.sign(5); c.sign(-3);
createObject("java", "io.github.xdecock.luceecoverage.Coverage").stop();
path = root & "src/Calc.cfc";
out["lines"] = cov.lines(path);
decisions = [];
for (d in cov.branches(path)) {
    arms = [];
    for (arm in d.arms) arms.append(arm.label & ":" & arm.hits);
    decisions.append(d.kind & " line " & d.line & " reached=" & d.reached & " " & arrayToList(arms, ",") & " covered " & d.covered & "/" & d.total);
}
out["decisions"] = decisions;
writeOutput(serializeJSON(out));
</cfscript>
