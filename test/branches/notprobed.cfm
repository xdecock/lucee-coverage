<cfscript>
// What the agent cannot probe is said (docs/usage.md: not-probed): a page whose compiled method is too large for the JVM once the jump probes,
// or the probes of the argument defaults, are in it. A small page has no entry, and a large one compiled again from a small source has none any
// more. Java and CFML analysis, the reports, offsets.json and fileHits. The source is written here. Prints PASS/FAIL lines (see notprobed.sh).
header name="Content-Type" value="text/plain";
setting requesttimeout = 600;
function check(ok, what) { writeOutput((ok ? "PASS" : "FAIL") & ": " & what & chr(10)); }
function listed(cov, path) {
    var found = [];
    for (var n in cov.getBranchesNotMeasured(path)) found.append(n.line & " " & n.reason);
    return arrayToList(found, ", ");
}
function inExpressions(cov, path) {
    var count = 0;
    for (var d in cov.branches(path)) if (listFind("and,or,ternary,elvis", d.kind)) count++;
    return count;
}
function write(name, lines) { fileWrite(src & "/NP_" & name & ".cfc", arrayToList(lines, chr(10))); return src & "/NP_" & name & ".cfc"; }
// one statement with this many chains of 149 operators. The method a page compiles to differs by engine (measured with the agent, one component per count):
// with the jump probes it is past the JVM limit from 10 chains on Lucee 5.3, 5.4, 7.1 and 8.0 and only from 12 on 6.0 to 7.0, where 10 are measured in full;
// without them it still compiles with 16 on every engine (5.3 and 5.4 stop at 18, the others at 20). 14 is over on every engine with the probes only.
function withChains(chains) {
    var list = [];
    for (var i = 1; i <= chains; i++) list.append(repeatString("a && ", 149) & "a");
    return ["component {", "    function f( a ) {", "        var x = [ " & arrayToList(list, ", ") & " ];", "        var y = a ? 1 : 2;", "    }", "}"];
}
// a function with this many defaults that are expressions, a hundred on a line
function withDefaults(count) {
    var lines = ["component {", "    function f("];
    var row = [];
    for (var i = 1; i <= count; i++) {
        row.append("p#i# = now()");
        if (i % 100 == 0 || i == count) {
            lines.append(arrayToList(row) & (i == count ? "" : ","));
            row = [];
        }
    }
    lines.append("    ) {");
    lines.append("        return 1;");
    lines.append("    }");
    lines.append("}");
    return lines;
}

root = getTempDirectory() & "branches-stale"; // the folder of the /stale mapping (Application.cfc)
src = root & "/src";
files = {"large": write("large", withChains(14)), "small": write("small", withChains(1)), "defaults": write("defaults", withDefaults(2000)), "fewDefaults": write("fewDefaults", withDefaults(2))};
java = createObject("java", "io.github.xdecock.luceecoverage.Coverage");
for (name in files) java.recompile(files[name]); // an earlier run of this page left the same names compiled

covs = {};
probe = new luceecoverage.Coverage(root = root, mapping = "/stale", source = "src");
caps = probe.capabilities();
analyses = ["java"];
if (caps.parser == "astFromPath") analyses.append("cfml");
else writeOutput("SKIP: the CFML analysis (parser " & caps.parser & ")" & chr(10));
for (a in analyses) covs[a] = new luceecoverage.Coverage(root = root, mapping = "/stale", source = "src", analysis = a);
probes = caps.pseudoConstructorLogged; // the agent is there: the bundle has no probe to miss
jumps = caps.expressions;
if (!jumps) writeOutput("SKIP: the jump probes (" & caps.expressionsReason & ")" & chr(10));
if (!probes) writeOutput("SKIP: the probes of the defaults (no agent)" & chr(10));

covs["java"].begin();
for (name in files) createObject("component", "stale.NP_" & name).f(true);
java.stop();

defaultLines = [];
for (i = 3; i <= 22; i++) defaultLines.append(i);
wantDefaults = probes ? arrayToList(defaultLines.map(function(l) { return l & " not-probed"; }), ", ") : "";
for (a in analyses) {
    cov = covs[a];
    check(listed(cov, files.large) == (jumps ? "3 not-probed, 4 not-probed" : ""), a & ": large: not measured [" & listed(cov, files.large) & "]");
    check(inExpressions(cov, files.large) == 0, a & ": large: no decision inside an expression (" & inExpressions(cov, files.large) & ")");
    l = cov.lines(files.large);
    check(l[3] > 0 && l[4] > 0, a & ": large: its lines are measured");
    check(listed(cov, files.small) == "", a & ": small: nothing is left out [" & listed(cov, files.small) & "]");
    check(inExpressions(cov, files.small) == (jumps ? 299 : 0), a & ": small: its decisions (" & inExpressions(cov, files.small) & ")");
    check(listed(cov, files.defaults) == wantDefaults, a & ": defaults: not measured [" & left(listed(cov, files.defaults), 120) & "]");
    check(!structKeyExists(cov.lines(files.defaults), 3), a & ": defaults: a line that is not logged is not an executable line");
    check(listed(cov, files.fewDefaults) == "", a & ": fewDefaults: nothing is left out [" & listed(cov, files.fewDefaults) & "]");
    check(structKeyExists(cov.lines(files.fewDefaults), 3) == probes, a & ": fewDefaults: the line of the defaults");
}
hits = covs["java"].fileHits(files.defaults);
check(structKeyExists(hits, "defaultsNotLogged") == probes && (!probes || arrayLen(hits.defaultsNotLogged) == 20), "fileHits: defaults says what it lacks");
check(!structKeyExists(covs["java"].fileHits(files.fewDefaults), "defaultsNotLogged"), "fileHits: fewDefaults has no such key");

// the reports, and offsets.json read back
out = root & "/out";
measured = covs["java"].measure().files;
measured = measured.filter(function(f) { return find("NP_", f.file) > 0; });
for (a in analyses) {
    unanalysed = covs[a].analyzeBranches(measured);
    summary = covs[a].write(measured, [], out, false, true, unanalysed);
    names = (summary.notProbed ?: []);
    want = (probes ? ["defaults"] : []);
    if (jumps) want.append("large");
    check(arrayToList(names) == arrayToList(want.map(function(n) { return "src/NP_" & n & ".cfc"; })), a & ": summary.notProbed " & serializeJSON(names));
    check(find("NOT PROBED", fileRead(out & "/summary.txt")) > 0 == (arrayLen(want) > 0), a & ": summary.txt says it");
    check((summary.branches.expressionLinesNotMeasured ?: 0) == (jumps ? 2 : 0), a & ": " & (summary.branches.expressionLinesNotMeasured ?: 0) & " lines with expression branches not measured");
    again = covs[a].reportFromOffsets(out & "/offsets.json", out & "/again", true);
    check(arrayToList(again.notProbed ?: []) == arrayToList(names) && (again.branches.expressionLinesNotMeasured ?: 0) == (jumps ? 2 : 0), a & ": the same from offsets.json");
}
directoryDelete(out, true);

// compiled again from a small source: nothing is missing any more
write("large", withChains(1));
write("defaults", withDefaults(2));
java.recompile(files.large);
java.recompile(files.defaults);
covs["java"].begin();
createObject("component", "stale.NP_large").f(true);
createObject("component", "stale.NP_defaults").f(true);
java.stop();
for (a in analyses) {
    cov = covs[a];
    check(listed(cov, files.large) == "" && listed(cov, files.defaults) == "", a & ": after a recompile nothing is left out [" & listed(cov, files.large) & listed(cov, files.defaults) & "]");
    check(inExpressions(cov, files.large) == (jumps ? 299 : 0), a & ": after a recompile large has its decisions (" & inExpressions(cov, files.large) & ")");
}
</cfscript>
