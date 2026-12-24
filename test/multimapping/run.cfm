<cfscript>
// One folder reachable through two Lucee mappings, the application's (/viaA) and the webroot's (/src/...): what ran through one must be in the report
// asked through the other (see run.sh). The statements of a component that others inherit from are recorded by page class, so they are on the class of
// the mapping the code ran through. Prints PASS/FAIL lines, and the figures of each case.
header name="Content-Type" value="text/plain";
function check(ok, what) {
    writeOutput((ok ? "PASS" : "FAIL") & ": " & what & chr(10));
}
function note(text) {
    writeOutput("  " & text & chr(10));
}
function fileOf(cov, name) {
    var m = cov.measure();
    for (var f in m.files) { if (f.file == name) return f; }
    throw("not measured: " & name & " skipped=" & serializeJSON(m.skipped));
}
function coveredLines(entry) {
    var out = [];
    for (var l in entry.lines) { if (entry.lines[l] > 0) out.append(l); }
    out.sort("numeric");
    return arrayToList(out);
}
function figures(entry) {
    return entry.covered & " of " & entry.executable & " (lines " & coveredLines(entry) & ")";
}
j = createObject("java", "io.github.xdecock.luceecoverage.Coverage");
root = expandPath("/");
function coverage(mapping, source = "src", root = variables.root) {
    return new luceecoverage.Coverage(root = arguments.root, mapping = arguments.mapping, source = arguments.source);
}
// Base1.cfc: greet() is lines 4-5, walk() 9-10, never() 15-16; Child1.cfc extends it and runs greet and walk

// 0. One class only: nothing changes, no extra field. First: every file is loaded through the mapping of the report, so a report through the webroot's
// mapping loads it there too.
cov = coverage("/viaA");
cov.begin();
new viaA.Plain().run();
j.stop();
single = fileOf(cov, "src/Plain.cfc");
note("Plain.cfc, loaded through /viaA only: " & figures(single));
note("mappings " & serializeJSON(single.mappings ?: []));
check(!structKeyExists(single, "mappings") && coveredLines(single) == "4", "a file loaded through one mapping only is reported as it was, with no mappings key");

// 1. The code runs through /viaA, the report is built with the webroot's mapping (/src): the figures of a class nobody ran were reported.
cov = coverage("/src");
cov.begin();
new viaA.Child1().run();
j.stop();
viaWebroot = fileOf(cov, "src/Base1.cfc");
viaApp = fileOf(coverage("/viaA"), "src/Base1.cfc");
note("Base1.cfc, ran through /viaA: report through /src " & figures(viaWebroot) & ", through /viaA " & figures(viaApp) & ", mappings " & serializeJSON(viaWebroot.mappings ?: []));
check(coveredLines(viaWebroot) == "4,5,9,10", "the report through the mapping that did not run the code has its lines (" & coveredLines(viaWebroot) & ")");
check(coveredLines(viaApp) == "4,5,9,10" && viaApp.executable == viaWebroot.executable, "same figures through either mapping");
check(arrayLen(viaWebroot.mappings ?: []) == 2 && arrayFind(viaWebroot.mappings, "/src") && arrayFind(viaWebroot.mappings, "/viaA"), "the file says which mappings were merged: " & serializeJSON(viaWebroot.mappings ?: []));

// 2. The other way round: it ran through the webroot, the report is asked through /viaA.
cov = coverage("/viaA");
cov.begin();
new src.Child2().run();
j.stop();
viaApp = fileOf(cov, "src/Base2.cfc");
note("Base2.cfc, ran through the webroot: report through /viaA " & figures(viaApp));
check(coveredLines(viaApp) == "4,5,9,10", "same the other way round (" & coveredLines(viaApp) & ")");

// 3. Run through both in one capture: the hits are added.
cov = coverage("/viaA");
cov.begin();
new viaA.Child3A().run();   // extends viaA.Base3
new src.Child3W().run();    // extends src.Base3: another class of the same file
new src.Child3W().run();
j.stop();
both = fileOf(cov, "src/Base3.cfc");
note("Base3.cfc, ran once through /viaA and twice through the webroot: " & figures(both) & ", hits " & serializeJSON(both.lines) & ", mappings " & serializeJSON(both.mappings ?: []));
check(both.lines["4"] == 3 && both.lines["5"] == 3 && both.lines["10"] == 6 && both.lines["15"] == 0, "a file run through two mappings has the sum of their hits: " & both.lines["4"] & "," & both.lines["5"] & "," & both.lines["10"] & "," & both.lines["15"]);

// 4. A file edited between the loads through two mappings. Lucee 6 and later drop the page of the earlier compilation: it is not measured (what it
// recorded belongs to a source that is gone, as for any file compiled again) and the report is the one of the latest compilation. Lucee 5.3 keeps it:
// two classes of two sources, and nothing is guessed, the file is reported as not measured.
fileWrite(root & "gen/Edited.cfc", "component {" & chr(10) & "function a() { var x = 1; return x; }" & chr(10) & "}");
cov = coverage("/gen", "gen");
cov.begin();
new genA.Edited().a();
fileWrite(root & "gen/Edited.cfc", "component {" & chr(10) & "function a() { var x = 1; var y = 2; return x + y; }" & chr(10) & "}");
new gen.Edited().a();
j.stop();
m = cov.measure();
mine = m.files.filter(function(f) { return f.file == "gen/Edited.cfc"; });
refused = m.skipped.filter(function(f) { return f.file == "gen/Edited.cfc"; });
if (arrayLen(mine)) {
    note("Edited.cfc, compiled again through the other mapping: " & figures(mine[1]) & ", offsets " & serializeJSON(mine[1].offsets) & ", mappings " & serializeJSON(mine[1].mappings ?: []));
    check(structCount(mine[1].offsets) == 3 && !structKeyExists(mine[1], "mappings"), "the earlier compilation is left out: the latest one has its 3 statements");
} else {
    note("Edited.cfc, compiled again through the other mapping: not measured, " & (arrayLen(refused) ? refused[1].reason : "no reason"));
    check(arrayLen(refused) == 1 && findNoCase("do not list the same statements", refused[1].reason), "both compilations are still loaded: the file is reported as not measured, nothing is guessed");
}

// 5. The counted jumps of an expression (agent started with =expressions): added jump by jump.
if (j.countsJumps()) {
    cov = coverage("/src");
    cov.begin();
    new viaA.TernaryChild().run(1);
    new src.TernaryChild().run(-1);
    j.stop();
    t = fileOf(cov, "src/TernaryBase.cfc");
    note("jumps: " & serializeJSON(t.jumps ?: []));
    check(arrayLen(t.jumps ?: []) >= 1 && t.jumps[1]["fall"] + t.jumps[1]["taken"] == 2 && t.jumps[1]["fall"] == 1, "the jumps of the classes are added: " & serializeJSON(t.jumps ?: []));
} else {
    writeOutput("SKIP: the recorder does not count jumps (the agent without =expressions)" & chr(10));
}
</cfscript>
