<cfscript>
// A page compiled BEFORE the agent (Lucee's class cache keeps it): what the API says about it. preagent.sh runs this page three times on the same class
// cache: without the agent (url.phase=compile), with the agent, and with the agent started with pseudoconstructor=off.
header name="Content-Type" value="text/plain; charset=utf-8";
here = getDirectoryFromPath(getCurrentTemplatePath());
if ((url.phase ?: "") == "compile") {
    savecontent variable="ignored" { new pre.PseudoOnly(); new pre.TagOnly(); new pre.Func().f(); new pre.Hollow(); }
    writeOutput("compiled");
    abort;
}
cov = new luceecoverage.Coverage(root = here, mapping = "/pre", source = "src");
cov.begin();
savecontent variable="ignored" { new pre.PseudoOnly(); new pre.TagOnly(); new pre.Func().f(); new pre.Hollow(); }
createObject("java", "io.github.xdecock.luceecoverage.Coverage").stop();
writeOutput("pseudoConstructorLogged=" & cov.capabilities().pseudoConstructorLogged & chr(10));
for (name in ["PseudoOnly", "TagOnly", "Func", "Hollow"]) {
    path = here & "src/" & name & ".cfc";
    hits = cov.lines(path);
    parts = [];
    for (k in structKeyArray(hits).sort("numeric")) parts.append(k & "=" & hits[k]);
    writeOutput(name & ": lines [" & arrayToList(parts, " ") & "]");
    for (n in cov.getBranchesNotMeasured(path)) writeOutput(" not measured: line " & n.line & " " & n.reason);
    writeOutput(chr(10));
}
</cfscript>
