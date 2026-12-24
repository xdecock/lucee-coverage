<cfscript>
// Runs the fixtures with the recorder on, then lists the decisions the finder sees in each of them (see run.sh).
header name="Content-Type" value="text/plain";
if (url.keyExists("series")) {
    // what run.sh needs to know before it compares: the engine's version and whether it can analyse branches from the tree of astFromPath (capabilities(): the CFML finder
    // it checks reads that tree; an engine parsed by its compiler, parser "compiler", has no tree for it: statements.sh and expressions.sh check those)
    caps = new luceecoverage.Coverage(root = expandPath("/"), mapping = "/fixture", source = "src").capabilities();
    writeOutput(server.lucee.version & " " & (caps.branches && caps.parser == "astFromPath"));
    abort;
}
root = expandPath("/");
// mode prepared: the "full" level, whose begin() parses the sources in a thread while the fixtures run.
coverage = new luceecoverage.Coverage(root = root, mapping = "/fixture", source = "src", level = (url.mode ?: "") == "prepared" ? "full" : "line");
coverage.begin();
include "record.cfm";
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
    // a decision of a region Lucee never logs (the pseudo-constructor), its else if, and one that has a statement that is logged
    n = counter.count([
        {"kind": "if", "line": 1, "offset": 999, "parent": 0, "arms": [{"label": "then", "exact": true, "implicit": false}, {"label": "else", "exact": true, "implicit": true}]},
        {"kind": "if", "line": 3, "parent": 1, "arms": [{"label": "then", "exact": true, "implicit": false}, {"label": "else", "exact": true, "implicit": true}]},
        {"kind": "if", "line": 5, "offset": 999, "parent": 0, "arms": [{"label": "then", "offset": 10, "exact": true, "implicit": false}]},
        {"kind": "loop", "line": 7, "parent": 0, "arms": [{"label": "body", "offset": 10, "exact": false, "implicit": false}]}], {"10": 2});
    writeOutput("pseudo-constructor: unlogged=" & n.map(function(d) { return d.unlogged; }).toList() & " kept=" & arrayLen(counter.measurable(n)) & " lines=" & counter.unloggedLines(n).toList() & chr(10));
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
if ((url.mode ?: "") == "outside") {
    // An export whose paths leave the root (a file elsewhere, a ".." out of it, a sibling folder that starts with the root's name): none is read,
    // and the reason does not tell what the file holds.
    out = getTempDirectory() & "branches-" & createUUID();
    coverage.write(measured.files, measured.skipped, out, false, true);
    data = deserializeJSON(fileRead(out & "/offsets.json"));
    elsewhere = getTempDirectory() & "outside-" & createUUID() & ".txt";
    fileWrite(elsewhere, "secret" & chr(10));
    data.files["src/Calc.cfc"].path = elsewhere;
    data.files["src/Mix.cfc"].path = root & "src/../../" & getFileFromPath(elsewhere);
    data.files["src/Edge.cfc"].path = reReplace(root, "/$", "") & "2/src/Edge.cfc";
    data.files["src/Calc.cfc"].crc32 = "00000000";
    fileWrite(out & "/outside.json", serializeJSON(data));
    result = coverage.reportFromOffsets(out & "/outside.json", out & "-from", false);
    writeOutput("skipped: " & serializeJSON(result.skipped) & chr(10));
    writeOutput("files: " & result.files & chr(10));
    writeOutput("leaked: " & (findNoCase("secret", serializeJSON(result.skipped)) > 0 || findNoCase("00000000", serializeJSON(result.skipped)) > 0 || findNoCase("CRC", serializeJSON(result.skipped)) > 0) & chr(10));
    fileDelete(elsewhere);
    // What java.io.File puts under a root and CFML reads elsewhere: a relative path (from the folder of the template, not of the JVM) and a
    // resource with a scheme. The root here is the working folder of the JVM, so both would pass a check of their canonical form alone.
    cwd = createObject("java", "java.io.File").init(".").getCanonicalPath();
    wide = new luceecoverage.Coverage(root = cwd, mapping = "/fixture", source = "src");
    scheme = "ram://outside-" & createUUID() & ".cfm";
    fileWrite(scheme, "x = 1;" & chr(10));
    fileWrite(out & "/relative.json", serializeJSON({"version": 1, "files": {"relative": {"path": "run.cfm", "offsets": {"0": 1}}, "scheme": {"path": scheme, "offsets": {"0": 1}}}}));
    read = wide.readExport(out & "/relative.json");
    writeOutput("relative and scheme: " & serializeJSON(read.skipped.map(function(s) { return s.file & ": " & s.reason; })) & chr(10));
    writeOutput("read: " & arrayLen(read.files) & chr(10));
    fileDelete(scheme);
    // the file system root as the root of the project: the same files and the same figures, under paths from "/"
    folder = replace(createObject("java", "java.io.File").init(root & "src").getCanonicalPath(), "\", "/", "all");
    whole = new luceecoverage.Coverage(root = "/", mapping = "/fixture", source = mid(folder, 2, len(folder)));
    wholeFiles = whole.measure().files;
    writeOutput("root /: files " & (arrayLen(wholeFiles) == arrayLen(measured.files) && arrayLen(wholeFiles) > 0) & chr(10));
    calc = folder & "/Calc.cfc";
    writeOutput("root /: lines " & (serializeJSON(whole.lines(calc)) == serializeJSON(coverage.lines(calc))) & chr(10));
    writeOutput("root /: branches " & (arrayLen(whole.branches(calc)) > 0 && arrayLen(whole.branches(calc)) == arrayLen(coverage.branches(calc))) & ", not measured " & arrayLen(whole.getBranchesNotMeasured(calc)) & chr(10));
    whole.write(wholeFiles, [], out, false, true);
    writeOutput("root /: cobertura source " & reMatch("<source>[^<]*</source>", fileRead(out & "/cobertura.xml"))[1] & ", export root " & deserializeJSON(fileRead(out & "/offsets.json")).root & chr(10));
    writeOutput("root /: rebuilt files " & (arrayLen(whole.filesFromOffsets(out & "/offsets.json")) == arrayLen(wholeFiles)) & chr(10));
    // no source folder (source = ""): the templates are under the root itself. The same files, under paths from there, and the same figures.
    flat = new luceecoverage.Coverage(root = root & "src", mapping = "/fixture", source = "");
    flatFiles = flat.measure().files;
    names = arrayToList(measured.files.map(function(f) { return reReplace(f.file, "^src/", ""); }).sort("text"));
    writeOutput("no source folder: files " & (compare(arrayToList(flatFiles.map(function(f) { return f.file; }).sort("text")), names) == 0) & chr(10));
    writeOutput("no source folder: lines " & (serializeJSON(flat.lines(calc)) == serializeJSON(coverage.lines(calc))) & chr(10));
    writeOutput("no source folder: branches " & (arrayLen(flat.branches(calc)) > 0 && arrayLen(flat.branches(calc)) == arrayLen(coverage.branches(calc))) & ", not measured " & arrayLen(flat.getBranchesNotMeasured(calc)) & chr(10));
    directoryDelete(out, true);
    directoryDelete(out & "-from", true);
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
