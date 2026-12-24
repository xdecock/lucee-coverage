<cfscript>
// Runs the fixtures with the recorder on, then lists the decisions the finder sees in each of them (see run.sh).
header name="Content-Type" value="text/plain";
root = expandPath("/");
// mode prepared: the "full" level, whose begin() parses the sources in a thread while the fixtures run.
coverage = new luceecoverage.Coverage(root = root, mapping = "/fixture", source = "src", level = (url.mode ?: "") == "prepared" ? "full" : "line");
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
createObject("java", "io.github.xdecock.luceecoverage.Coverage").stop();
measured = coverage.measure();
if ((url.mode ?: "") == "unit") {
    // Edge cases that the fixtures do not produce.
    counter = new luceecoverage.Branches();
    // a decision whose own offset Lucee does not log: how often it was reached is unknown, not 0
    n = counter.count([{"kind": "if", "line": 1, "offset": 999, "parent": 0, "arms": [
        {"label": "then", "offset": 10, "exact": true, "implicit": false},
        {"label": "else", "exact": true, "implicit": true}]}], {"10": 2});
    writeOutput("unlogged decision: reached=" & n[1].reached & " then=" & n[1].arms[1].hits & " else measurable=" & n[1].arms[2].measurable & " covered " & n[1].covered & "/" & n[1].total & chr(10));
    // a string expression whose literal has no position is reported on the line of its tag, not on line 0
    noPosition = {"type": "Program", "body": [{"type": "CFMLTag", "name": "loop", "start": {"line": 5}, "attributes": [
        {"type": "Attribute", "name": "condition", "value": {"type": "StringLiteral", "value": "a and b"}}]}]};
    writeOutput("string expression without a position: lines " & serializeJSON(new luceecoverage.StringExpressions().lines(noPosition)) & chr(10));
    // The jumps of a ?: inside an if test, as Lucee 5.3 records them (in the order of the code, in the method of the function) and
    // as 6.0 and later do (the ?: in a method of its own, listed after the statement): the same figures.
    source = getTempDirectory() & "elvis-" & createUUID() & ".cfc";
    fileWrite(source, "component {" & chr(10) & "function f(a) { if (g(a) ?: false) { return 1; } return 2; }" & chr(10) & "}");
    finder = new luceecoverage.Expressions();
    expected = finder.find(source);
    ifJump = {"method": "udfCall", "line": 2, "fall": 0, "taken": 2, "opcode": 153};
    elvisJump = {"method": "udfCall", "line": 2, "fall": 2, "taken": 1, "opcode": 199};
    for (recorded in [{name: "5.3", jumps: [elvisJump, ifJump]}, {name: "6.0", jumps: [ifJump, {"method": "el1", "line": 2, "fall": 2, "taken": 1, "opcode": 199}]}]) {
        arms = [];
        for (d in finder.count(expected, recorded.jumps).decisions) { for (arm in d.arms) { arms.append(d.kind & " " & arm.label & " " & arm.hits); } }
        arms.sort("text");
        writeOutput("?: in an if test, jumps of " & recorded.name & ": " & arrayToList(arms, ", ") & chr(10));
    }
    // Everything on one line: the three jumps Lucee adds for the try come before the one of the ?: written after it.
    fileWrite(source, "component {" & chr(10) & "function f(a) { var x = 0; try { x = g(a); } catch (any e) { x = 1; } var y = x ?: 2; return y; }" & chr(10) & "}");
    recorded = [];
    for (jump in [[153, 0, 4], [198, 0, 0], [198, 4, 3], [198, 5, 2]]) {
        recorded.append({"method": "udfCall", "line": 2, "opcode": jump[1], "fall": jump[2], "taken": jump[3]});
    }
    for (d in finder.count(finder.find(source), recorded).decisions) {
        if (d.kind == "elvis") { writeOutput("?: after a try on one line: left " & d.arms[1].hits & ", right " & d.arms[2].hits & chr(10)); }
    }
    fileDelete(source);
    // every file unanalysed: no branch to count, so the same "0" in cobertura.xml and in summary.txt
    out = getTempDirectory() & "branches-" & createUUID();
    coverage.write(measured.files, [], out, false, false, [{"file": "a.cfc", "reason": "boom"}]);
    xml = fileRead(out & "/cobertura.xml");
    writeOutput("all unanalysed, branch-rate of the root: " & reMatch('branch-rate="[^"]*" lines-covered', xml)[1] & chr(10));
    writeOutput(fileRead(out & "/summary.txt"));
    directoryDelete(out, true);
    // the level given to init() decides whether report() writes branch figures; a call can still say otherwise
    for (variant in [{level: "line"}, {level: "full"}, {level: "line", withBranches: true}, {level: "full", withBranches: false}]) {
        leveled = new luceecoverage.Coverage(root = root, mapping = "/fixture", source = "src", level = variant.level);
        out = getTempDirectory() & "branches-" & createUUID();
        if (structKeyExists(variant, "withBranches")) { leveled.report(out, false, variant.withBranches); } else { leveled.report(out); }
        writeOutput("level " & variant.level & (structKeyExists(variant, "withBranches") ? ", withBranches " & variant.withBranches : "") & ": branches in summary.txt " & (findNoCase("Branch coverage", fileRead(out & "/summary.txt")) > 0) & chr(10));
        directoryDelete(out, true);
    }
    try {
        new luceecoverage.Coverage(root = root, mapping = "/fixture", source = "src", level = "nope");
    } catch (any e) {
        writeOutput("level nope: " & e.type & ": " & e.message & chr(10));
    }
    abort;
}
if (listFindNoCase("report,plain,prepared", url.mode ?: "")) {
    // The reports with branch figures (mode report) or without (plain: they must be what they were before branches existed).
    // The timestamp and the folder of this checkout are masked.
    out = getTempDirectory() & "branches-" & createUUID();
    // The order of the classes in cobertura.xml is the order of the files: by name, not the one of the file system.
    measured.files = measured.files.sort(function(a, b) { return compare(a.file, b.file); });
    unanalysed = url.mode != "plain" ? coverage.analyzeBranches(measured.files) : [];
    // prepared: the thread parsed every file, and the report is the one of mode report
    if (url.mode == "prepared") writeOutput("prepared files: " & coverage.preparedFiles() & " of " & arrayLen(measured.files) & chr(10));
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
files = measured.files;
include "listing.cfm";
for (s in measured.skipped) writeOutput("SKIPPED " & s.file & ": " & s.reason & chr(10));
</cfscript>
