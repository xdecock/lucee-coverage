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
// The 2 statements of this page that sit between the two readings (the call and the second reading) are recorded too, and the 4 newlines
// between the tags of part.cfm: text Lucee logs as statements, which the report leaves out.
check(after - before - 2 - 4 == hitCount(shapes) + hitCount(part), "every recorded statement of Shapes.cfc and part.cfm is in the report (" & (after - before - 2 - 4) & " recorded, " & (hitCount(shapes) + hitCount(part)) & " reported)");
check(hitCount(shapes) > 0 && hitCount(part) > 0, "closures and the include ran");
check(structCount(shapes) > hitCount(shapes), "never() is measurable and not run");

// 2. A file edited and compiled again inside one capture: the offsets of the first compilation are not statements of the second.
// Lucee before 6.1 may keep the page of a file it already checked whatever inspectTemplate the application sets (seen on 5.3, 5.4 and 6.0), so there the pool is cleared to make
// the edit compile again; 6.1 and later compile it by themselves and the clear is not made (the check stays the one that tests inspectTemplate = "always").
engineVersion = listToArray(server.lucee.version, ".");
engineBefore61 = engineVersion[1] < 6 || (engineVersion[1] == 6 && engineVersion[2] < 1);
function recompileNeeded() { if (engineBefore61) pagePoolClear(); }
function variant(padding) {
    fileWrite(root & "/src/Edited.cfc", "component {" & chr(10) & repeatString(" ", padding) & "function a() { var x = 1; return x; }" & chr(10) & "}");
    recompileNeeded();
}
gen = new luceecoverage.Coverage(root = root, mapping = "/gen", source = "src");
gen.begin();
variant(0);
new gen.Edited().a();
variant(40);
new gen.Edited().a();
// The source is no longer the one the capture first recorded, so measure() skips the file (the stale-source rule); fileHits() still shows the page it is now.
function edited() { return j.fileHits(root & "/src/Edited.cfc").offsets; }
function skippedEdited(result) {
    return result.files.filter(function(f) { return f.file == "src/Edited.cfc"; }).len() == 0
        && result.skipped.filter(function(s) { return s.file == "src/Edited.cfc" && findNoCase("not the one that was recorded", s.reason); }).len() == 1;
}
m = gen.measure();
check(skippedEdited(m), "a file edited and compiled again inside one capture is skipped: " & serializeJSON(m.skipped));
check(structCount(edited()) == 2 && hitCount(edited()) == 2, "after a recompile the page has its own 2 statements, found " & structCount(edited()) & " (hit " & hitCount(edited()) & ")");
// ... and again, with another number of statements: it is the latest compilation that is read.
fileWrite(root & "/src/Edited.cfc", "component {" & chr(10) & "function a() { var x = 1; var y = 2; var z = 3; return x + y + z; }" & chr(10) & "}");
recompileNeeded();
new gen.Edited().a();
check(skippedEdited(gen.measure()), "and after a second one");
check(structCount(edited()) == 4 && hitCount(edited()) == 4, "a second recompile is read as the latest one: " & structCount(edited()) & " statements (hit " & hitCount(edited()) & ")");
check(j.staleHits() > 0, "what the earlier compilations recorded at offsets the page lacks is counted, not silently dropped: " & j.staleHits());
// recompile() drops what was recorded of the file: what runs next is measured
j.recompile(root & "/src/Edited.cfc");
new gen.Edited().a();
reported = gen.measure().files.filter(function(f) { return f.file == "src/Edited.cfc"; });
check(arrayLen(reported) == 1 && structCount(reported[1].offsets) == 4 && hitCount(reported[1].offsets) == 4, "after recompile() the file is measured again: " & (arrayLen(reported) ? structCount(reported[1].offsets) & " statements (hit " & hitCount(reported[1].offsets) & ")" : "skipped"));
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
// A fence on its own line is not reported (lines 4, 8, 9, 15, 17, 22, 24, 26 and 28 of Island.cfc); the hits of a tag are not asserted here: section 6 does, line by line.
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
    new fixture.Island().later();
    include "/fixture/TagScript.cfm";
    include "/fixture/Nested.cfm";
    new fixture.Nested().run();
}
j.stop();
// later(): two islands with no statement between them, the HTML of the second one is on its own line (27), on Lucee 6 too.
checkLines("Island.cfc", [3, 5, 6, 7, 10, 11, 21, 23, 27, 29], [14, 16, 18], [4, 8, 9, 15, 17, 22, 24, 25, 26, 28]); // no fence is a line
checkLines("TagScript.cfm", [1, 3, 4, 5, 7, 11], [8]);
checkLines("Nested.cfm", [1, 3, 5, 7, 9, 11, 12, 16, 18, 20, 22, 24], [13]);
checkLines("Nested.cfc", [3, 5, 7, 9, 11, 12, 16, 18, 20, 22, 23], [13]);

// 6. What every tag and every statement reports, line by line (tags.json, written from what Lucee 6.1, 6.2 and 7.1 report: the three agree).
// One character a source line: + the line is reported and ran, 0 it is reported and did not run, - it is not reported, ? it differs by engine.
// A snippet whose lines differ on the engines before 6.1 has a "linesBefore61" next to its "lines".
// Lucee logs the literal text between two tags (a newline, a space, a line of HTML) as a statement. Whitespace is not code and is left out of
// the report; a line of HTML is counted on the line of its first visible character, so an HTML block that is skipped is an uncovered line.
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
// A tag the engine does not have (an extension that is not installed, a lighter image) cannot be compiled: the engine itself refuses the snippet with
// "undefined tag [cfx]". That refusal, and only that, skips the snippet, loudly; any other error is a failure. On an engine that has the tag nothing is skipped.
skipped = {};
for (n in names) {
    try { savecontent variable="local.ignored" { include "/tagsgen/#n#"; } }
    catch (any e) {
        refused = reFindNoCase("^undefined tag \[(cf\w+)\]", e.message, 1, true);
        if (refused.pos[1] == 1) skipped[n] = mid(e.message, refused.pos[2], refused.len[2]);
        else failures.append(n & ": " & e.message);
    }
}
j.stop();
// A snippet may write to the response (a cfflush, a cfcontent): start the lines of the checks on a fresh one.
writeOutput(chr(10));
measured = snippets.measure();
mismatch = [];
for (n in names) {
    if (structKeyExists(skipped, n)) continue;
    found = measured.files.filter(function(f) { return f.file == "src/" & n; });
    if (!arrayLen(found)) { mismatch.append(n & " is not measured"); continue; }
    actual = patternOf(tagRoot & "/src/" & n, found[1].lines);
    // a snippet may carry its own lines for the engines before 6.1 ("linesBefore61"); 6.1 and later keep "lines"
    expected = engineBefore61 && structKeyExists(spec.tags[n], "linesBefore61") ? spec.tags[n].linesBefore61 : spec.tags[n].lines;
    if (!sameAs(actual, expected)) mismatch.append("#n# is #actual#, expected #expected#");
    if (structKeyExists(spec.tags[n], "offsets") && serializeJSON(structKeyArray(found[1].offsets).sort("numeric").map(function(k) { return val(k); })) != serializeJSON(spec.tags[n].offsets)) {
        mismatch.append(n & " has the statements at " & arrayToList(structKeyArray(found[1].offsets).sort("numeric")) & ", expected " & arrayToList(spec.tags[n].offsets));
    }
}
check(!arrayLen(failures), "every snippet runs" & (arrayLen(failures) ? ": " & arrayToList(failures, "; ") : ""));
for (n in names) {
    if (structKeyExists(skipped, n)) writeOutput("SKIP: " & n & ": this engine has no <" & skipped[n] & "> tag (undefined tag), its lines are not checked" & chr(10));
}
if (structCount(skipped)) {
    missing = {};
    for (n in skipped) missing[skipped[n]] = true;
    writeOutput("SKIP: " & structCount(skipped) & " of " & structCount(spec.tags) & " snippets skipped, tags missing on this engine: " & arrayToList(structKeyArray(missing).sort("text")) & chr(10));
}
check(!arrayLen(mismatch), (structCount(spec.tags) - structCount(skipped)) & " snippets report the lines expected" & (structCount(skipped) ? " (" & structCount(skipped) & " skipped, see SKIP)" : "") & (arrayLen(mismatch) ? ": " & arrayToList(mismatch, "; ") : ""));
// 7. An arm that holds only HTML is measured, after a CFML comment too: the text is listed where it can be read, and the arm is found there.
fileWrite(tagRoot & "/src/arms.cfm", arrayToList(["<cfset x = false>", "<cfif x>", "<p>a</p>", "</cfif>", "<cfif x>", "<!--- c --->", "<p>b</p>", "<cfelse>", "<p>c</p>", "</cfif>", ""], chr(10)));
arms = new luceecoverage.Coverage(root = tagRoot, mapping = "/tagsgen", source = "src", level = "full");
arms.begin();
savecontent variable="local.ignored" { include "/tagsgen/arms.cfm"; }
j.stop();
lines = arms.lines(tagRoot & "/src/arms.cfm");
found = arms.branches(tagRoot & "/src/arms.cfm").map(function(d) {
    return d.arms.map(function(a) { return a.measurable ? a.hits : "n/a"; }).toList("/");
}).toList(" ");
check(found == "0/1 0/1" && (lines["3"] ?: -1) == 0 && (lines["7"] ?: -1) == 0 && (lines["9"] ?: 0) == 1,
    "an arm that holds only HTML is measured, a comment before the HTML does not hide its line: arms #found#, lines #serializeJSON(lines)#");
// 8. A .cfs file is script from its first character: its statements are on their lines, and the wrapper the engine logs around it is not one of them.
fileWrite(tagRoot & "/src/plain.cfs", arrayToList(["a = 1;", "if (a == 2) {", "    b = 2;", "}", "c = 3;", ""], chr(10)));
cfs = new luceecoverage.Coverage(root = tagRoot, mapping = "/tagsgen", source = "src", level = "full");
cfs.begin();
include "/tagsgen/plain.cfs";
j.stop();
lines = cfs.lines(tagRoot & "/src/plain.cfs");
found = cfs.branches(tagRoot & "/src/plain.cfs").map(function(d) { return d.arms.map(function(a) { return a.measurable ? a.hits : "n/a"; }).toList("/"); }).toList(" ");
reported = structKeyArray(lines).sort("numeric").map(function(l) { return l & ":" & lines[l]; }).toList(" ");
check(reported == "1:1 2:1 3:0 5:1" && found == "0/1", "a .cfs file reports its own lines and branches: lines #reported#, arms #found#");
// 9. A byte order mark is not counted by the engine's offsets: every statement is on its line, live and from an offsets.json.
fileWrite(tagRoot & "/src/bom.cfm", chr(65279) & arrayToList(["<cfset a = 1>", "<cfset b = 2>", "<cfif a eq 2>", "<p>x</p>", "</cfif>", ""], chr(10)), "utf-8");
bom = new luceecoverage.Coverage(root = tagRoot, mapping = "/tagsgen", source = "src");
bom.begin();
savecontent variable="local.ignored" { include "/tagsgen/bom.cfm"; }
j.stop();
function lineList(lines) { return structKeyArray(lines).sort("numeric").map(function(l) { return l & ":" & lines[l]; }).toList(" "); }
reported = lineList(bom.lines(tagRoot & "/src/bom.cfm"));
bom.report(tagRoot & "/bomout", true);
again = bom.filesFromOffsets(tagRoot & "/bomout/offsets.json").filter(function(f) { return f.file == "src/bom.cfm"; });
fromExport = arrayLen(again) ? lineList(again[1].lines) : "not there";
check(reported == "1:1 2:1 3:1 4:0" && fromExport == reported, "a file with a byte order mark reports its own lines: live #reported#, from offsets.json #fromExport#");
// 10. A carriage return alone ends a line (old Mac files): every statement is on its line, live, partial and from an offsets.json.
fileWrite(tagRoot & "/src/mac.cfm", arrayToList(["<cfset x = false>", "<cfif x>", "<p>a</p>", "</cfif>", "<cfset f = function() { return 1; }>", ""], chr(13)));
mac = new luceecoverage.Coverage(root = tagRoot, mapping = "/tagsgen", source = "src");
mac.begin();
savecontent variable="local.ignored" { include "/tagsgen/mac.cfm"; }
j.stop();
reported = lineList(mac.lines(tagRoot & "/src/mac.cfm"));
partial = mac.partialLines(tagRoot & "/src/mac.cfm").map(function(p) { return p.line; }).toList(" ");
mac.report(tagRoot & "/macout", true);
again = mac.filesFromOffsets(tagRoot & "/macout/offsets.json").filter(function(f) { return f.file == "src/mac.cfm"; });
fromExport = arrayLen(again) ? lineList(again[1].lines) : "not there";
check(reported == "1:1 2:1 3:0 5:1" && fromExport == reported && partial == "5", "carriage returns end lines: live #reported#, from offsets.json #fromExport#, partial line #partial#");
// 11. A UTF-16 file with a byte order mark is read as the engine reads it.
fileWrite(tagRoot & "/src/wide.cfm", arrayToList(["<cfset x = false>", "<cfif x and true>", "<p>a</p>", "</cfif>", "<cfset b = 2>", ""], chr(10)), "utf-16");
wide = new luceecoverage.Coverage(root = tagRoot, mapping = "/tagsgen", source = "src", level = "full");
wide.begin();
savecontent variable="local.ignored" { include "/tagsgen/wide.cfm"; }
j.stop();
reported = lineList(wide.lines(tagRoot & "/src/wide.cfm"));
found = wide.branches(tagRoot & "/src/wide.cfm").map(function(d) { return d.arms.map(function(a) { return a.measurable ? a.hits : "n/a"; }).toList("/"); }).toList(" ");
wide.report(tagRoot & "/wideout", true);
again = wide.filesFromOffsets(tagRoot & "/wideout/offsets.json").filter(function(f) { return f.file == "src/wide.cfm"; });
fromExport = arrayLen(again) ? lineList(again[1].lines) : "not there";
check(reported == "1:1 2:1 3:0 5:1" && fromExport == reported && found == "0/1", "a UTF-16 file reports its own lines and branches: live #reported#, from offsets.json #fromExport#, arms #found#");
// 12. A very long run of text is compiled in pieces (String.concat): it is still text, on the line of its first visible character.
fileWrite(tagRoot & "/src/long.cfm", arrayToList(["<cfset x = false>", "<cfif x>", repeatString("a", 200000), "</cfif>", "<cfif x>", repeatString(chr(233), 40000), "</cfif>", ""], chr(10)), "utf-8");
long = new luceecoverage.Coverage(root = tagRoot, mapping = "/tagsgen", source = "src");
long.begin();
savecontent variable="local.ignored" { include "/tagsgen/long.cfm"; }
j.stop();
reported = lineList(long.lines(tagRoot & "/src/long.cfm"));
check(reported == "1:1 2:1 3:0 5:1 6:0", "a very long text that is skipped is an uncovered line: #reported#");
directoryDelete(tagRoot, true);
directoryDelete(root, true);
</cfscript>
