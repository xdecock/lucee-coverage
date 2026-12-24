<cfscript>
// A page compiled BEFORE the agent (Lucee's class cache keeps it): what the API says about it. preagent.sh runs this page four times on the same class
// cache: without the agent (url.phase=compile), with the agent, with the agent started with pseudoconstructor=off, and with the agent
// (url.phase=recompile) for a page whose only logged statements are in a static block: not-instrumented, then recompile() and a new class initialisation.
header name="Content-Type" value="text/plain; charset=utf-8";
here = getDirectoryFromPath(getCurrentTemplatePath());
if ((url.phase ?: "") == "compile") {
    savecontent variable="ignored" { new pre.PseudoOnly(); new pre.TagOnly(); new pre.Func().f(); new pre.Hollow(); new pre.StaticOnly(); }
    writeOutput("compiled");
    abort;
}
cov = new luceecoverage.Coverage(root = here, mapping = "/pre", source = "src");
jc = createObject("java", "io.github.xdecock.luceecoverage.Coverage");
function report(label, name) {
    var path = here & "src/" & name & ".cfc";
    var hits = cov.lines(path);
    var parts = [];
    for (var k in structKeyArray(hits).sort("numeric")) parts.append(k & "=" & hits[k]);
    writeOutput(label & ": lines [" & arrayToList(parts, " ") & "]");
    for (var n in cov.getBranchesNotMeasured(path)) writeOutput(" not measured: line " & n.line & " " & n.reason);
    writeOutput(chr(10));
}
if ((url.phase ?: "") == "recompile") {
    // the class of StaticOnly was compiled without the agent: its static block ran, unlogged
    path = here & "src/StaticOnly.cfc";
    cov.begin();
    savecontent variable="ignored" { new pre.StaticOnly(); }
    jc.stop();
    report("before recompile", "StaticOnly");
    writeOutput("recompiled=" & (cov.recompile(path) >= 1) & chr(10));
    cov.begin();
    savecontent variable="ignored" { new pre.StaticOnly(); new pre.StaticOnly(); }
    jc.stop();
    report("after recompile", "StaticOnly");
    abort;
}
cov.begin();
savecontent variable="ignored" { new pre.PseudoOnly(); new pre.TagOnly(); new pre.Func().f(); new pre.Hollow(); new pre.StaticOnly(); }
jc.stop();
writeOutput("pseudoConstructorLogged=" & cov.capabilities().pseudoConstructorLogged & chr(10));
for (name in ["PseudoOnly", "TagOnly", "Func", "Hollow", "StaticOnly"]) report(name, name);
</cfscript>
