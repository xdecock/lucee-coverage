<cfscript>
// Checks the recorder: what it keeps and what it drops (see run.sh). Prints PASS/FAIL lines.
header name="Content-Type" value="text/plain";
j = createObject("java", "io.github.xdecock.luceecoverage.Coverage");
failed = 0;
function check(ok, what) {
    writeOutput((ok ? "PASS" : "FAIL") & ": " & what & chr(10));
}
function offsetsOf(cov, file) {
    var m = cov.measure();
    for (var f in m.files) { if (f.file == file) return f.offsets; }
    throw("not measured: " & file & " skipped=" & serializeJSON(m.skipped));
}
function hitCount(offsets) {
    var n = 0;
    for (var k in offsets) { if (offsets[k] > 0) n++; }
    return n;
}
root = "/tmp/recorder-root";
directoryCreate(root & "/src", true, true);
for (f in directoryList(root & "/src", false, "path")) fileDelete(f);

// 1. Closures, lambdas and an include: every statement that ran is reported, none is lost by the filter on the page's offsets.
cov = new luceecoverage.Coverage(root = expandPath("/"), mapping = "/fixture", source = "src");
cov.begin();
before = j.entries();
new fixture.Shapes().run(1);
after = j.entries();
j.stop();
shapes = offsetsOf(cov, "src/Shapes.cfc");
part = offsetsOf(cov, "src/part.cfm");
// The 2 statements of this page that sit between the two readings (the call and the second reading) are recorded too.
check(after - before - 2 == hitCount(shapes) + hitCount(part), "every recorded statement of Shapes.cfc and part.cfm is in the report (" & (after - before - 2) & " recorded, " & (hitCount(shapes) + hitCount(part)) & " reported)");
check(hitCount(shapes) > 0 && hitCount(part) > 0, "closures and the include ran");
check(structCount(shapes) > hitCount(shapes), "never() is measurable and not run");

// 2. A file edited and compiled again inside one capture: the offsets of the first compilation are not statements of the second.
function variant(padding) {
    fileWrite(root & "/src/Edited.cfc", "component {" & chr(10) & repeatString(" ", padding) & "function a() { var x = 1; return x; }" & chr(10) & "}");
}
gen = new luceecoverage.Coverage(root = root, mapping = "/gen", source = "src");
gen.begin();
variant(0);
new gen.Edited().a();
variant(40);
new gen.Edited().a();
m = gen.measure();
reported = m.files.filter(function(f) { return f.file == "src/Edited.cfc"; });
check(arrayLen(reported) == 1, "a file compiled again is measured" & (arrayLen(reported) ? "" : ": skipped, " & serializeJSON(m.skipped)));
if (arrayLen(reported)) {
    check(structCount(reported[1].offsets) == 2 && hitCount(reported[1].offsets) == 2, "after a recompile the page has its own 2 statements, found " & structCount(reported[1].offsets) & " (hit " & hitCount(reported[1].offsets) & ")");
}
// ... and again, with another number of statements: it is the latest compilation that is measured.
fileWrite(root & "/src/Edited.cfc", "component {" & chr(10) & "function a() { var x = 1; var y = 2; var z = 3; return x + y + z; }" & chr(10) & "}");
new gen.Edited().a();
reported = gen.measure().files.filter(function(f) { return f.file == "src/Edited.cfc"; });
check(arrayLen(reported) == 1 && structCount(reported[1].offsets) == 4 && hitCount(reported[1].offsets) == 4, "a second recompile is measured as the latest one: " & (arrayLen(reported) ? structCount(reported[1].offsets) & " statements (hit " & hitCount(reported[1].offsets) & ")" : "skipped"));
check(j.staleHits() > 0, "what the earlier compilations recorded at offsets the page lacks is counted, not silently dropped: " & j.staleHits());
j.stop();

// 3. Thousands of variants: the budget holds, the recorder keeps working, and the capture can be reset.
j.setMaxEntries(200);
j.start();
for (i = 1; i <= 300; i++) {
    fileWrite(root & "/src/M#i#.cfc", "component { function a() { return #i#; } }");
    createObject("component", "gen.M#i#").a();
}
j.stop();
check(j.entries() <= 200, "entries stay under the budget: " & j.entries());
check(j.droppedHits() > 0, "the dropped hits are counted: " & j.droppedHits());
out = root & "/out";
gen.write([], [], out);
check(fileRead(out & "/summary.txt") contains "WARNING #j.droppedHits()# hits were not recorded", "summary.txt says the figures are short");
j.start();
// Only the statements of this page that ran since start() are in: a few, not the 200 of the capture before.
check(j.entries() < 10 && j.droppedHits() == 0, "start() resets the entries (" & j.entries() & ") and the dropped count (" & j.droppedHits() & ")");
j.setMaxEntries(0);
check(j.maxEntries() >= 250000, "the automatic budget is back: " & j.maxEntries());

// ... a statement that has no room is counted at every hit, not only the first: 500 runs of a loop body are 500 dropped hits at least.
fileWrite(root & "/src/Loop.cfc", "component { function run() { var t = 0; for (var i = 1; i <= 500; i++) { t += i; } return t; } }");
j.setMaxEntries(1);
j.start();
new gen.Loop().run();
j.stop();
check(j.droppedHits() >= 500, "every hit of a statement with no room is counted: " & j.droppedHits());
j.setMaxEntries(0);

// 4. Nothing is recorded outside a capture, however many variants are compiled.
j.stop();
j.start();
j.stop();
base = j.entries();
for (i = 301; i <= 330; i++) {
    fileWrite(root & "/src/M#i#.cfc", "component { function a() { return #i#; } }");
    createObject("component", "gen.M#i#").a();
}
check(j.entries() == base, "no capture, no entries (" & base & " before, " & j.entries() & " after)");

// 5. Tag islands: a script component with tags in it, and tags, script and islands nested (tag > script > island > script > island > script).
// Every statement is on its own line, whatever the nesting and the engine (6.1 shifts the offsets of a script component, the report removes it).
// Not asserted here (section 6 does, line by line): the hits of a tag, which include the text after it, and the lines of the fences and of <cfscript>.
function linesOf(file) {
    var measured = islands.measure();
    for (var f in measured.files) { if (f.file == file) return f.lines; }
    throw("not measured: " & file & " skipped=" & serializeJSON(measured.skipped));
}
function checkLines(file, ran, never, absent = []) {
    var lines = linesOf("src/" & file);
    var wrong = [];
    for (var l in ran) { if (!structKeyExists(lines, l) || lines[l] < 1) wrong.append("#l# should have run"); }
    for (var l in never) { if (!structKeyExists(lines, l) || lines[l] != 0) wrong.append("#l# should be reported and not run"); }
    for (var l in absent) { if (structKeyExists(lines, l)) wrong.append("#l# should not be reported"); }
    check(!arrayLen(wrong), file & ": " & (arrayLen(wrong) ? arrayToList(wrong, ", ") : arrayLen(ran) & " lines ran, " & arrayLen(never) & " did not, " & arrayLen(absent) & " are not reported"));
}
islands = new luceecoverage.Coverage(root = expandPath("/"), mapping = "/fixture", source = "src");
islands.begin();
savecontent variable="local.ignored" {
    new fixture.Tags().run(1);
    new fixture.Impl().run(1);
    new fixture.Script().run(1);
    new fixture.Island().run();
    include "/fixture/TagScript.cfm";
    include "/fixture/Nested.cfm";
    include "/fixture/Blocks.cfm";
    new fixture.Nested().run();
}
j.stop();
checkLines("Island.cfc", [3, 5, 6, 7, 10, 11], [14, 16, 18]);
checkLines("TagScript.cfm", [1, 3, 4, 5, 7, 11], [8]);
checkLines("Nested.cfm", [1, 3, 5, 7, 9, 11, 12, 16, 18, 20, 22, 24], [13]);
// Block tags: the closing line of a loop, an if, a switch, a try, an output, a savecontent, a lock, a function and a script block is a reported line that ran;
// the closing lines of a cfcase and of a cfdefaultcase are not reported at all. </cfcatch> and </cffinally> are reported by Lucee 7 and not by 6.1: not asserted.
checkLines("Blocks.cfm", [1, 2, 3, 4, 6, 7, 10, 11, 15, 16, 21, 22, 23, 27, 28, 30, 31, 32, 33, 34, 35, 36, 37, 38, 39, 40, 44, 45, 46, 47, 48, 49],
    [5, 9, 13, 19, 25, 42], [14, 17, 20, 41, 43, 50]);
checkLines("Nested.cfc", [3, 5, 7, 9, 11, 12, 16, 18, 20, 22, 23], [13]);

// 6. What every tag and every statement reports, line by line (tags.json, written by hand from what Lucee 6.1, 6.2 and 7.1 report, the three agree).
// One character a source line: + the line is reported and ran, 0 it is reported and did not run, - it is not reported, ? it differs by engine.
// The recorder reports the literal text between two tags (a newline, a space) as a statement of its own, at its first character: that is the line
// of the tag before it, which is why a closing tag, </cfif> or </cfscript>, is a reported line and a closing </cfcase> is not (see docs/usage.md).
function patternOf(file, lines) {
    var count = arrayLen(fileRead(file).listToArray(chr(10), true));
    var p = "";
    for (var i = 1; i <= count; i++) p &= structKeyExists(lines, i) ? (lines[i] > 0 ? "+" : "0") : "-";
    return p;
}
function sameAs(actual, expected) {
    if (len(actual) != len(expected)) return false;
    for (var i = 1; i <= len(actual); i++) { if (mid(expected, i, 1) != "?" && mid(expected, i, 1) != mid(actual, i, 1)) return false; }
    return true;
}
spec = deserializeJSON(fileRead(getDirectoryFromPath(getCurrentTemplatePath()) & "tags.json"));
// The components of section 5 ran in one capture: a tag component, one that implements an interface, and a script component of every statement.
mismatch = [];
for (c in spec.components) {
    actual = patternOf(expandPath("/fixture/" & c), linesOf("src/" & c));
    if (!sameAs(actual, spec.components[c])) mismatch.append("#c# is #actual#, expected #spec.components[c]#");
}
check(!arrayLen(mismatch), "components: " & (arrayLen(mismatch) ? arrayToList(mismatch, "; ") : structCount(spec.components) & " files report the lines expected, none of the statements of the pseudo-constructor"));
// Snippets: one template per tag (or per habit), run in one capture, flush last.
tagRoot = "/tmp/recorder-tags";
if (directoryExists(tagRoot)) directoryDelete(tagRoot, true);
directoryCreate(tagRoot & "/src", true, true);
names = structKeyArray(spec.tags).sort("text");
for (n in names) fileWrite(tagRoot & "/src/" & n, spec.tags[n].src);
snippets = new luceecoverage.Coverage(root = tagRoot, mapping = "/tagsgen", source = "src");
snippets.begin();
failures = [];
for (n in names) {
    try { savecontent variable="local.ignored" { include "/tagsgen/#n#"; } }
    catch (any e) { failures.append(n & ": " & e.message); }
}
j.stop();
// A snippet may write to the response (a cfflush, a cfcontent): start the lines of the checks on a fresh one.
writeOutput(chr(10));
measured = snippets.measure();
mismatch = [];
for (n in names) {
    found = measured.files.filter(function(f) { return f.file == "src/" & n; });
    if (!arrayLen(found)) { mismatch.append(n & " is not measured"); continue; }
    actual = patternOf(tagRoot & "/src/" & n, found[1].lines);
    if (!sameAs(actual, spec.tags[n].lines)) mismatch.append("#n# is #actual#, expected #spec.tags[n].lines#");
    if (structKeyExists(spec.tags[n], "offsets") && serializeJSON(structKeyArray(found[1].offsets).sort("numeric").map(function(k) { return val(k); })) != serializeJSON(spec.tags[n].offsets)) {
        mismatch.append(n & " has the statements at " & arrayToList(structKeyArray(found[1].offsets).sort("numeric")) & ", expected " & arrayToList(spec.tags[n].offsets));
    }
}
check(!arrayLen(failures), "every snippet runs" & (arrayLen(failures) ? ": " & arrayToList(failures, "; ") : ""));
check(!arrayLen(mismatch), structCount(spec.tags) & " snippets report the lines expected" & (arrayLen(mismatch) ? ": " & arrayToList(mismatch, "; ") : ""));
directoryDelete(tagRoot, true);
directoryDelete(root, true);
</cfscript>
