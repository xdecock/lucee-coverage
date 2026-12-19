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
if ((url.mode ?: "") == "offsets") {
    // The reports rebuilt from offsets.json alone (see docs/usage.md) must be those of the run: same listing as mode report.
    out = getTempDirectory() & "branches-" & createUUID();
    from = out & "-from";
    coverage.write(measured.files, measured.skipped, out, false, true);
    coverage.reportFromOffsets(out & "/offsets.json", from, true);
    for (name in ["cobertura.xml", "summary.txt", "index.html"]) {
        text = fileRead(from & "/" & name);
        text = reReplace(text, 'timestamp="[0-9]+"', 'timestamp="T"');
        text = reReplace(text, "<source>[^<]*</source>", "<source>ROOT</source>");
        writeOutput("=== " & name & chr(10) & reReplace(text, "(</tr>)", "\1" & chr(10), "all") & chr(10));
    }
    directoryDelete(out, true);
    directoryDelete(from, true);
    abort;
}
if ((url.mode ?: "") == "changed") {
    // An export whose source is not the one on disk: that file is left out, with the reason, and the others are reported.
    out = getTempDirectory() & "branches-" & createUUID();
    coverage.write(measured.files, measured.skipped, out, false, true);
    data = deserializeJSON(fileRead(out & "/offsets.json"));
    writeOutput("hashes: " & arrayToList(structKeyArray(data.files).sort("text").map(function(f) { return f & "=" & len(data.files[f].crc32); })) & chr(10));
    data.files["src/Calc.cfc"].crc32 = "00000000";
    fileWrite(out & "/changed.json", serializeJSON(data));
    result = coverage.reportFromOffsets(out & "/changed.json", out & "-from", false);
    writeOutput("skipped: " & serializeJSON(result.skipped).replace(root, "ROOT/") & chr(10));
    writeOutput("files: " & result.files & chr(10));
    text = fileRead(out & "-from/summary.txt");
    writeOutput(text);
    directoryDelete(out, true);
    directoryDelete(out & "-from", true);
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
