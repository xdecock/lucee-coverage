<cfscript>
// Coverage.fileHits(path) and Coverage.recompile(path): what they say is what pageHitsOf(...) says for the same file, and a file that was rewritten is read
// again after recompile(), whatever the engine's freshness check says. Prints PASS/FAIL lines (see run.sh), and the figures of each case.
header name="Content-Type" value="text/plain";
passed = 0;
function check(ok, what) {
    writeOutput((ok ? "PASS" : "FAIL") & ": " & what & chr(10));
}
function note(text) {
    writeOutput("  " & text & chr(10));
}
j = createObject("java", "io.github.xdecock.luceecoverage.Coverage");
root = expandPath("/");
files = createObject("java", "java.nio.file.Files");
paths = createObject("java", "java.nio.file.Paths");
function bytesOf(path) { return files.readAllBytes(paths.get(path, [])); }
function hex8(value) { return right("00000000" & createObject("java", "java.lang.Long").toHexString(value), 8); }
function crcOf(path) {
    var crc = createObject("java", "java.util.zip.CRC32");
    crc.update(bytesOf(path));
    return hex8(crc.getValue());
}
function sortedKeys(offsets) {
    var keys = [];
    for (var k in offsets) keys.append(k);
    keys.sort("numeric");
    return keys;
}
function offsetsOf(fh) {
    var out = {};
    for (var k in fh.offsets) out[k] = fh.offsets[k];
    return out;
}
function hitsAt(fh, offset) { return fh.offsets[toString(offset)]; }
function totalHits(fh) { var n = 0; for (var k in fh.offsets) n += fh.offsets[k]; return n; }
// the figures Coverage.cfc reports for a file (it finds the page classes itself): what fileHits() must equal
function reference(mapping) {
    var m = new luceecoverage.Coverage(root = root, mapping = mapping, source = "src").measure();
    var byFile = {};
    for (var f in m.files) byFile[f.file] = f;
    return byFile;
}
function sameAsReference(fh, entry, what) {
    var same = structCount(fh.offsets) == structCount(entry.offsets);
    for (var k in entry.offsets) {
        if (!structKeyExists(fh.offsets, k) || fh.offsets[k] != entry.offsets[k]) same = false;
    }
    check(same, what & ": offsets equal (" & structCount(fh.offsets) & " statements)");
    check(structKeyExists(fh, "lines") && sameStruct(fh.lines, entry.lines), what & ": lines equal the report's lines (" & (structKeyExists(fh, "lines") ? structCount(fh.lines) : "none") & " lines)");
    check(fh.crc32 == entry.crc32 && fh.instrumented == entry.instrumented, what & ": crc32 " & fh.crc32 & " and instrumented " & fh.instrumented & " equal");
}
function sameStruct(a, b) {
    if (structCount(a) != structCount(b)) return false;
    for (var k in b) { if (!structKeyExists(a, k) || a[k] != b[k]) return false; }
    return true;
}
function errorOf(fn) {
    try { fn(); } catch (any e) { return {type: e.type, message: e.message}; }
    return {type: "", message: ""};
}
function caps() { return new luceecoverage.Coverage(root = root, mapping = "/viaA", source = "src").capabilities(); }

writeOutput("EXPECT " & (79 + (j.pseudoConstructorLogged() ? 6 : 0)) & chr(10));
try {
note("Lucee " & server.lucee.version & ", recorder " & j.version());

// 0. capabilities
c = caps();
check(c.recorderProfile == "java" && c.offsetUnit == "utf16" && c.fileHits === true && c.recompile === true && c.apiVersion == 1, "capabilities: recorderProfile java, fileHits and recompile true, apiVersion 1 (" & serializeJSON({p: c.recorderProfile, f: c.fileHits, r: c.recompile}) & ")");
check(j.supportsFileHits() && j.supportsRecompile(), "supportsFileHits() and supportsRecompile() from a request");

scriptPath = root & "src/Script.cfc";
// 1. before any capture: every statement at 0
before = j.fileHits(scriptPath);
check(before.instrumented && structCount(before.offsets) == 5 && totalHits(before) == 0, "before a capture: 5 statements, all 0 (" & structCount(before.offsets) & ")");
check(isStruct(before) && isStruct(before.offsets) && isSimpleValue(before.crc32) && len(before.crc32) == 8, "the answer is a struct with offsets, crc32 and instrumented");

// 2. a capture
j.start();
s = new viaA.Script();
s.greet("a"); s.greet("b"); s.greet("c");
live = j.fileHits(scriptPath);
check(totalHits(live) == 3 * 3 && structCount(live.offsets) == 5, "during the capture the hits are live: " & totalHits(live) & " hits of 5 statements (3 runs of greet, 3 statements each)");
s.greet("d");
live2 = j.fileHits(scriptPath);
check(totalHits(live2) == 12, "and move on with the capture: " & totalHits(live2));
include "/src/Tag.cfm";
new viaA.Child().run();
new src.Child().run();    // the same files through the webroot's mapping: another class of Base and Child
new src.Child().run();
new viaA.Bom().emoji();
new viaA.Props().run();
new viaA.Defaults().init();
new viaA.Empty();
j.stop();
frozen = j.fileHits(scriptPath);
s.greet("after the stop");
afterStop = j.fileHits(scriptPath);
check(serializeJSON(offsetsOf(frozen)) == serializeJSON(offsetsOf(afterStop)), "after stop() the answer is what the capture recorded, whatever runs next");

// 3. equal to what the page classes say
ref = reference("/viaA");
for (name in ["Script.cfc", "Tag.cfm", "Base.cfc", "Child.cfc", "Bom.cfc", "Iface.cfc", "Empty.cfc", "Props.cfc", "Defaults.cfc"]) {
    fh = j.fileHits(root & "src/" & name);
    check(structKeyExists(ref, "src/" & name), name & " is in the report");
    if (structKeyExists(ref, "src/" & name)) sameAsReference(fh, ref["src/" & name], name);
}
// cfernobyl's own way: the page class from the engine, pageHitsOf(...).getOffsets()
psi = createObject("java", "lucee.runtime.PageSourceImpl");
pc = getPageContext();
scriptPage = psi.best(pc.getPageSources("/viaA/Script.cfc")).loadPage(pc, false);
shift = (listFirst(server.lucee.version, ".") < 6 || (listFirst(server.lucee.version, ".") == 6 && listGetAt(server.lucee.version, 2, ".") < 2)) ? 10 : 0;
direct = j.pageHitsOf([scriptPage.getClass()], scriptPath, shift);
fh = j.fileHits(scriptPath);
same = structCount(fh.offsets) == direct.getOffsets().size();
for (e in direct.getOffsets().entrySet()) { if (!structKeyExists(fh.offsets, toString(e.getKey())) || fh.offsets[toString(e.getKey())] != e.getValue()) same = false; }
check(same && fh.crc32 == direct.getCrc32() && fh.instrumented == direct.isInstrumented(), "Script.cfc: equal to pageHitsOf([page class], path, shift).getOffsets()/getCrc32()/isInstrumented() (the script shift of the engine: 10 on 5.3 to 6.1, else 0, is applied by fileHits)");

// the lines: what lines( path ) of Coverage.cfc says (it throws when the source is not the recorded one: none is), and pageHitsOf(...).getLines()
covForLines = new luceecoverage.Coverage(root = root, mapping = "/viaA", source = "src");
allSame = true;
for (name in ["Script.cfc", "Tag.cfm", "Base.cfc", "Child.cfc", "Bom.cfc", "Iface.cfc", "Empty.cfc", "Props.cfc", "Defaults.cfc"]) {
    if (!sameStruct(j.fileHits(root & "src/" & name).lines, covForLines.lines(root & "src/" & name))) { allSame = false; note("lines differ for " & name); }
}
check(allSame, "fileHits(path).lines equals lines(path) of Coverage.cfc for all 9 fixtures");
directLines = {};
for (e in direct.getLines().entrySet()) directLines[toString(e.getKey())] = e.getValue();
check(sameStruct(j.fileHits(scriptPath).lines, directLines) && structCount(directLines) == 5, "Script.cfc: lines equal pageHitsOf([page class], path, shift).getLines() (" & serializeJSON(directLines) & ")");
// a multi-line property declaration (lines 3 to 6, the first attribute is on line 4) and a multi-line statement
propLines = j.fileHits(root & "src/Props.cfc").lines;
note("Props.cfc lines " & serializeJSON(propLines) & "; offsets " & serializeJSON(offsetsOf(j.fileHits(root & "src/Props.cfc"))));
propSrc = fileRead(root & "src/Props.cfc");
note("Props.cfc source lines: " & arrayToList(listToArray(propSrc, chr(10), true).map(function(l, i) { return i & ":" & trim(l); }), " | "));
check(sameStruct(propLines, j.pseudoConstructorLogged() ? {"4": 1, "8": 1, "10": 1, "15": 1, "19": 1, "23": 1} : {"15": 1, "19": 1, "23": 1}), "Props.cfc (the bundle does not log the statements outside the functions): the multi-line property is on line 4 (its first attribute, not the keyword line 3), the multi-line assignment on its first line 10 and the multi-line call on 15: " & structKeyList(propLines));
dLines = j.fileHits(root & "src/Defaults.cfc").lines;
note("Defaults.cfc lines " & serializeJSON(dLines));
check(structCount(dLines) > 0 && structCount(j.fileHits(root & "src/Defaults.cfc").offsets) > 0, "Defaults.cfc (expression defaults, static block): has lines");
check(structIsEmpty(j.fileHits(root & "src/Iface.cfc").lines) && structIsEmpty(j.fileHits(root & "src/Empty.cfc").lines) && isStruct(j.fileHits(root & "src/Iface.cfc").lines), "an interface and an empty component: lines is {} (not absent), instrumented false");
check(sameStruct(before.lines, {"4": 0, "5": 0, "6": 0, "8": 0, "12": 0}), "before a capture: lines are there with 0 hits (" & serializeJSON(before.lines) & ")");

// specific figures
fhScript = j.fileHits(scriptPath);
check(totalHits(fhScript) == 12 && structCount(fhScript.offsets) == 5, "Script.cfc has 5 statements and the hits of the 4 runs of greet made while capturing (" & totalHits(fhScript) & " hits)");
fhBase = j.fileHits(root & "src/Base.cfc");
note("Base.cfc through two mappings, hits " & serializeJSON(offsetsOf(fhBase)));
check(structCount(fhBase.offsets) == 6, "Base.cfc has 6 statements");
fhChild = j.fileHits(root & "src/Child.cfc");
// 3 runs of Child.run (1 through viaA, 2 through the webroot): each statement of run() once per run, the two closures twice per run
check(totalHits(fhChild) > 0 && fhChild.instrumented, "Child.cfc (closures): counted, instrumented (" & totalHits(fhChild) & " hits)");
fhIface = j.fileHits(root & "src/Iface.cfc");
fhEmpty = j.fileHits(root & "src/Empty.cfc");
check(!fhIface.instrumented && structIsEmpty(fhIface.offsets) && !fhEmpty.instrumented && structIsEmpty(fhEmpty.offsets), "an interface and an empty component: instrumented false, offsets {}, no error");
fhTag = j.fileHits(root & "src/Tag.cfm");
check(fhTag.instrumented && totalHits(fhTag) > 0, "a tag template is counted (" & structCount(fhTag.offsets) & " statements, " & totalHits(fhTag) & " hits)");

// 4. a BOM and an astral character: offsets are UTF-16 units from the start of the text, the BOM is not counted, the CRC has it
bomPath = root & "src/Bom.cfc";
bomBytes = bytesOf(bomPath);
check(bomBytes[1] == -17 && bomBytes[2] == -69 && bomBytes[3] == -65, "the fixture starts with a byte order mark");
bomText = createObject("java", "java.lang.String").init(bomBytes, "UTF-8"); // the BOM stays as U+FEFF at 0: indexOf counts UTF-16 units
bom = j.fileHits(bomPath);
// the statements Lucee counts: two declarations, then the return, which the engine places at the end of its keyword (as for any file)
wanted = [bomText.indexOf("var smile") - 1, bomText.indexOf("var after") - 1, bomText.indexOf("return after") - 1 + len("return")];
note("Bom.cfc offsets " & serializeJSON(sortedKeys(bom.offsets)) & ", expected " & serializeJSON(wanted));
check(structKeyExists(bom.offsets, wanted[1]) && structKeyExists(bom.offsets, wanted[2]) && structCount(bom.offsets) == 3, "offsets of the statements around the emoji are UTF-16 units from the start, the BOM not counted");
check(bom.crc32 == crcOf(bomPath) && totalHits(bom) == 3, "crc32 is the one of the raw bytes, BOM included (" & bom.crc32 & "); the three statements ran once");
withoutBom = createObject("java", "java.util.zip.CRC32");
withoutBom.update(bomBytes, 3, arrayLen(bomBytes) - 3);
check(hex8(withoutBom.getValue()) != bom.crc32, "a crc32 of the bytes without the BOM would be another one");

// 5. a new capture starts from zero
j.start();
check(totalHits(j.fileHits(scriptPath)) == 0 && j.fileHits(scriptPath).instrumented, "after start() the hits of the earlier capture are gone");
j.stop();

// 6. errors: type lucee.coverage.page, with the path in the message
e1 = errorOf(function() { j.fileHits(root & "src/DoesNotExist.cfc"); });
check(e1.type == "lucee.coverage.page" && findNoCase("DoesNotExist.cfc", e1.message), "an unknown path throws lucee.coverage.page with the path (" & e1.type & ": " & left(e1.message, 90) & ")");
fileWrite(root & "gen/Broken.cfc", "component { function a( { return 1; } }");
e2 = errorOf(function() { j.fileHits(root & "gen/Broken.cfc"); });
check(e2.type == "lucee.coverage.page" && findNoCase("Broken.cfc", e2.message), "a file that does not compile throws lucee.coverage.page with the path (" & left(e2.message, 90) & ")");
e3 = errorOf(function() { j.fileHits("/etc/hostname"); });
check(e3.type == "lucee.coverage.page" && findNoCase("/etc/hostname", e3.message), "a file under no mapping throws lucee.coverage.page (" & left(e3.message, 90) & ")");
e4 = errorOf(function() { j.recompile("/etc/hostname"); });
check(e4.type == "lucee.coverage.page", "recompile of a file under no mapping throws lucee.coverage.page");

// the rules of the path: a regular CFML file under a mapping, symlinks resolved
fileWrite(root & "gen/notes.txt", "not cfml");
e5 = errorOf(function() { j.fileHits(root & "gen/notes.txt"); });
check(e5.type == "lucee.coverage.page" && findNoCase("not a CFML file", e5.message), "a .txt file under a mapping is refused (" & left(e5.message, 90) & ")");
e6 = errorOf(function() { j.fileHits(root & "gen"); });
check(e6.type == "lucee.coverage.page" && findNoCase("not a regular file", e6.message), "a directory is refused (" & left(e6.message, 90) & ")");
outsideCfm = getTempDirectory() & "outside-" & createUUID() & ".cfm";
fileWrite(outsideCfm, "<cfset x = 1>");
linkPath = paths.get(root & "gen/Link.cfm", []);
files.deleteIfExists(linkPath);
noAttributes = createObject("java", "java.lang.reflect.Array").newInstance(createObject("java", "java.lang.Class").forName("java.nio.file.attribute.FileAttribute"), 0);
files.createSymbolicLink(linkPath, paths.get(outsideCfm, []), noAttributes);
e7 = errorOf(function() { j.fileHits(root & "gen/Link.cfm"); });
check(e7.type == "lucee.coverage.page" && findNoCase("not under a mapping", e7.message), "a symlink in a mapping that leads out of it is refused (" & left(e7.message, 90) & ")");
e8 = errorOf(function() { j.recompile(root & "gen/Link.cfm"); });
check(e8.type == "lucee.coverage.page", "recompile refuses it too");
files.deleteIfExists(linkPath);
fileDelete(outsideCfm);
fileDelete(root & "gen/notes.txt");

// 7. recompile: a mapping that never looks at the file again (inspect "never")
function source(n, extra = "") {
    // n statements of x += 1 between the declaration and the return
    var body = "var x = 0;";
    for (var i = 1; i <= n; i++) body &= " x += 1;";
    return "component { function a() { " & body & extra & " return x; } }";
}
function put(path, text, pinned = true) {
    var w = createObject("java", "java.io.FileWriter").init(path);
    w.write(text);
    w.close();
    if (pinned) createObject("java", "java.io.File").init(path).setLastModified(1700000000000); // the modification date does not change either
}
genPath = root & "gen/R.cfc";
put(genPath, source(1));
j.start();
check(createObject("component", "genN.R").a() == 1, "gen/R.cfc, version 1, ran");
put(genPath, source(2));
stale = createObject("component", "genN.R").a();
note("without recompile(), inspect never and the same modification date: a() = " & stale & " (1 = the engine still runs the old page)");
check(stale == 1, "the mapping really serves the old page until recompile() (so the next checks mean something)");
started = getTickCount();
ok = true;
detail = [];
for (n = 2; n <= 7; n++) {
    put(genPath, source(n));
    flushed = j.recompile(genPath);
    runs = n;                       // a different number of requests each time: the old hits must not be added to the new
    got = 0;
    for (r = 1; r <= runs; r++) got = createObject("component", "genN.R").a();
    fh = j.fileHits(genPath);
    keys = sortedKeys(fh.offsets);
    returnHits = fh.offsets[keys[arrayLen(keys)]];
    good = got == n && fh.crc32 == crcOf(genPath) && structCount(fh.offsets) == n + 2 && returnHits == runs && fh.instrumented && flushed >= 1;
    detail.append(n & ":" & (good ? "ok" : "BAD a()=" & got & " crc=" & fh.crc32 & "/" & crcOf(genPath) & " statements=" & structCount(fh.offsets) & " returnHits=" & returnHits & "/" & runs & " flushed=" & flushed));
    if (!good) ok = false;
}
elapsed = getTickCount() - started;
note("six rewrites (same modification date), recompile, request: " & arrayToList(detail, " ") & " in " & elapsed & " ms");
check(ok, "recompile: after each rewrite the next request runs the new source, fileHits has its statements and CRC, and the hits of the earlier compilations are gone");
check(elapsed < 20000, "the six rewrites took " & elapsed & " ms");

// same size, same date, other content
put(genPath, source(3, " x += 0;"));
j.recompile(genPath);
createObject("component", "genN.R").a();
crcA = j.fileHits(genPath).crc32;
put(genPath, source(3, " x -= 0;"));
j.recompile(genPath);
createObject("component", "genN.R").a();
fh = j.fileHits(genPath);
check(fh.crc32 == crcOf(genPath) && fh.crc32 != crcA && totalHits(fh) == 6, "a rewrite of the same size and date is read again too (crc " & crcA & " then " & fh.crc32 & ", " & totalHits(fh) & " hits of the new one)");

// the array overload and what recompile says
put(genPath, source(1));
put(root & "gen/R2.cfc", source(1));
n = j.recompile([genPath, root & "gen/R2.cfc"]);
single = j.recompile(genPath);
check(n == 2 * single && single >= 1, "recompile(array) flushes each path (" & n & " page sources for 2 files, " & single & " for one)");
check(createObject("component", "genN.R").a() == 1 && j.fileHits(genPath).crc32 == crcOf(genPath), "and the next request reads the file again");

// recompile of a file nobody loaded is not an error, and hits recorded for the file in the capture are dropped
put(root & "gen/Never.cfc", source(1));
check(j.recompile(root & "gen/Never.cfc") >= 1, "recompile of a file that was never loaded is not an error");
j.stop();

// 8. Coverage.cfc: the thin calls
cov = new luceecoverage.Coverage(root = root, mapping = "/viaA", source = "src");
viaCfc = cov.fileHits(scriptPath);
check(viaCfc.crc32 == crcOf(scriptPath) && structCount(viaCfc.offsets) == 5, "Coverage.cfc fileHits() answers the same");
put(genPath, source(2));
check(cov.recompile(genPath) >= 1 && cov.recompile([genPath]) >= 1, "Coverage.cfc recompile() takes a path and an array");

// 9. the page of a request that is not the one that loaded it: another request sees the same thing (the lookup is per call, nothing is kept)
j.start();
new viaB.Script().greet("b");
viaB = j.fileHits(scriptPath);
check(totalHits(viaB) > 0 && structCount(viaB.offsets) == 5, "a page loaded through a third mapping (/viaB, same folder as /viaA) is found too (" & totalHits(viaB) & " hits)");
j.stop();

// 10. recompile of a page with a static { } block (the agent logs the block once per initialisation of the class: pseudoConstructorLogged; the bundle does not)
staticLogged = c.pseudoConstructorLogged === true;
if (staticLogged) {
    function staticSource(n) {
        var body = "";
        for (var i = 1; i <= n; i++) body &= chr(10) & chr(9) & chr(9) & "v" & i & " = " & i & ";";
        return "component {" & chr(10) & chr(9) & "static {" & body & chr(10) & chr(9) & "}" & chr(10) & chr(9) & "function run() { return static.v1; }" & chr(10) & "}" & chr(10);
    }
    // the hits by line: a static statement on line 3 + i
    function staticLines(path) {
        var src = fileRead(path);
        var by = {};
        var fh = j.fileHits(path);
        for (var k in fh.offsets) {
            var ln = 1;
            for (var ch = 1; ch <= int(k); ch++) if (mid(src, ch, 1) == chr(10)) ln++;
            by[ln] = fh.offsets[k];
        }
        var parts = [];
        for (var key in structKeyArray(by).sort("numeric")) parts.append(key & "=" & by[key]);
        return arrayToList(parts, " ");
    }
    sp = root & "gen/S.cfc";
    put(sp, staticSource(2));
    j.start();
    new genN.S();
    new genN.S();
    note("static block, first load, two instances: " & staticLines(sp));
    check(serializeJSON(j.fileHits(sp).lines) == '{"3":1,"4":1,"6":0}', "static block: fileHits().lines is the same as the lines computed from the offsets: " & serializeJSON(j.fileHits(sp).lines));
    check(staticLines(sp) == "3=1 4=1 6=0", "a static block runs once per class initialisation: its lines have 1 hit after two instances");
    j.recompile(sp);
    note("static block, after recompile, no instance yet: " & staticLines(sp));
    check(staticLines(sp) == "3=0 4=0 6=0", "recompile() while the block already ran in the capture: its lines stay, with 0 hits (the hits of the old class are dropped)");
    new genN.S();
    new genN.S();
    note("static block, after recompile, two instances: " & staticLines(sp));
    check(staticLines(sp) == "3=1 4=1 6=0", "after recompile(), the new class initialises again and its lines count 1, not 2 (no stale registry of the old class)");
    j.recompile(sp);
    new genN.S();
    check(staticLines(sp) == "3=1 4=1 6=0", "a second recompile: the same");
    put(sp, staticSource(3));
    j.recompile(sp);
    new genN.S();
    check(staticLines(sp) == "3=1 4=1 5=1 7=0", "a rewrite with one more static statement and recompile(): the three lines have 1 hit, the old keys are gone");
    j.stop();
}
} catch (any e) {
    writeOutput("FAIL: the run stopped with " & e.type & ": " & e.message & " at line " & (arrayLen(e.tagContext) ? e.tagContext[1].line : "?") & chr(10));
}
</cfscript>
