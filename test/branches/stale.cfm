<cfscript>
// The stale-source rule (contract v2 4.7): when the CRC-32 of the file on disk is not the one of the recording, lines() throws lucee.coverage.page,
// branches() and partialLines() are [], getBranchesNotMeasured() is [{line: 1, reason: "stale-source"}] and fileHits() answers (the current compile's
// offsets and the recording's crc32, which the consumer compares). An unchanged file answers as before. Global instance, forRequest( id ) and the trailing id,
// with the Java and the CFML analysis. Prints PASS/FAIL lines (see stale.sh).
header name="Content-Type" value="text/plain";
function check(ok, what) { writeOutput((ok ? "PASS" : "FAIL") & ": " & what & chr(10)); }
function typeOf(cov, path, id) {
    try { arguments.id.len() ? cov.lines(path, id) : cov.lines(path); return "no error"; } catch (any e) { return e.type; }
}
function crcOf(path) {
    var crc = createObject("java", "java.util.zip.CRC32");
    crc.update(createObject("java", "java.nio.file.Files").readAllBytes(createObject("java", "java.nio.file.Paths").get(path, [])));
    return right("00000000" & createObject("java", "java.lang.Long").toHexString(crc.getValue()), 8);
}
root = getTempDirectory() & "branches-stale";
good = root & "/src/Good.cfc";
bad = root & "/src/Bad.cfc";
source = "component { function f(a) { if (a) { return 1; } return 2; } }";
fileWrite(good, source);
fileWrite(bad, source);
java = createObject("java", "io.github.xdecock.luceecoverage.Coverage");
analyses = ["java", "cfml"];
instances = {};
for (a in analyses) {
    try {
        instances[a] = new luceecoverage.Coverage(root = root, mapping = "/stale", source = "src", analysis = a);
    } catch (any e) {
        check(false, a & " analysis: " & e.message);
    }
}
for (a in structKeyArray(instances)) instances[a].begin();
new stale.Good().f(true);
new stale.Bad().f(true);
req = "stale-req";
java.beginRequest(req, getPageContext());
new stale.Bad().f(false);
new stale.Good().f(false);
java.endRequest(req);
java.stop();
// before the edit: both files answer as always (lines, branches, no stale-source)
for (a in structKeyArray(instances)) {
    for (scope in ["global", "scoped", "trailing"]) {
        cov = scope == "scoped" ? instances[a].forRequest(req) : instances[a];
        id = scope == "trailing" ? req : "";
        label = a & " / " & scope & " / unchanged: ";
        check(typeOf(cov, bad, id) == "no error", label & "lines() answers");
        nm = len(id) ? cov.getBranchesNotMeasured(bad, id) : cov.getBranchesNotMeasured(bad);
        check(arrayLen(nm) == 0, label & "getBranchesNotMeasured() is []: " & serializeJSON(nm));
    }
}
before = {};
for (a in structKeyArray(instances)) before[a] = {"lines": serializeJSON(instances[a].lines(good)), "branches": serializeJSON(instances[a].branches(good)), "partial": serializeJSON(instances[a].partialLines(good))};
crcBefore = java.fileHits(bad).crc32;
// the edit
newSource = source & " // edited";
fileWrite(bad, newSource);
for (a in structKeyArray(instances)) {
    for (scope in ["global", "scoped", "trailing"]) {
        cov = scope == "scoped" ? instances[a].forRequest(req) : instances[a];
        id = scope == "trailing" ? req : "";
        label = a & " / " & scope & " / stale: ";
        check(typeOf(cov, bad, id) == "lucee.coverage.page", label & "lines() throws lucee.coverage.page, got " & typeOf(cov, bad, id));
        try { cov.lines(bad); } catch (any e) {
            check(findNoCase(crcOf(bad), e.message) && findNoCase(crcBefore, e.message), label & "the message has both CRCs: " & e.message);
        }
        check(arrayLen(len(id) ? cov.branches(bad, id) : cov.branches(bad)) == 0, label & "branches() is []");
        check(arrayLen(len(id) ? cov.partialLines(bad, id) : cov.partialLines(bad)) == 0, label & "partialLines() is []");
        nm = len(id) ? cov.getBranchesNotMeasured(bad, id) : cov.getBranchesNotMeasured(bad);
        check(serializeJSON(nm) == '[{"line":1,"reason":"stale-source"}]', label & "getBranchesNotMeasured() is the one stale-source entry: " & serializeJSON(nm));
        // the unchanged file next to it is untouched
        check(typeOf(cov, good, id) == "no error", label & "the unchanged file's lines() still answers");
        check(arrayLen(len(id) ? cov.getBranchesNotMeasured(good, id) : cov.getBranchesNotMeasured(good)) == 0, label & "the unchanged file is not stale-source");
    }
    check(serializeJSON(instances[a].lines(good)) == before[a].lines && serializeJSON(instances[a].branches(good)) == before[a].branches && serializeJSON(instances[a].partialLines(good)) == before[a].partial, a & ": the unchanged file answers exactly as before the edit");
    check(arrayLen(instances[a].branches(good)) > 0 || a == "cfml" && !instances[a].capabilities().branches, a & ": the unchanged file still has its decisions");
}
// fileHits never throws on the stale file and never compares: it has data and a crc32
try {
    fh = java.fileHits(bad);
    check(structCount(fh.offsets) > 0 && fh.instrumented, "fileHits() answers for the stale file, with offsets: " & structCount(fh.offsets));
    // whichever compile the page is now (the engine may have compiled the new source), the crc32 is the recording's: the call never compares
    check(fh.crc32 == crcBefore && crcBefore != crcOf(bad), "fileHits().crc32 " & fh.crc32 & " is the one of the recording " & crcBefore & " (new source " & crcOf(bad) & "): the consumer compares");
    fh2 = instances.keyExists("java") ? instances["java"].fileHits(bad) : instances["cfml"].fileHits(bad);
    check(fh2.crc32 == fh.crc32, "Coverage.cfc fileHits() answers the same");
} catch (any e) {
    check(false, "fileHits() threw on the stale file: " & e.message);
}
// the source back as it was: not stale any more
fileWrite(bad, source);
for (a in structKeyArray(instances)) check(typeOf(instances[a], bad, "") == "no error" && arrayLen(instances[a].getBranchesNotMeasured(bad)) == 0, a & ": the source back as recorded is not stale");
// A source edited after it ran and BEFORE anything was asked about it: the CRC is the one of the recording (the first statement that ran), not the
// one of the disk when the report is made. Early.cfc runs itself; Maker.cfc only through a closure made before the capture and run by Runner.cfc
// (its hits are kept by page class, not by path).
early = root & "/src/Early.cfc";
maker = root & "/src/Maker.cfc";
makerSource = "component { function make() { return function(a) { if (a) { return 1; } return 2; }; } }";
fileWrite(early, source);
fileWrite(maker, makerSource);
fileWrite(root & "/src/Runner.cfc", "component { function run(c) { return c(true); } }");
closure = new stale.Maker().make();
cov = new luceecoverage.Coverage(root = root, mapping = "/stale", source = "src");
cov.begin();
java.beginRequest("early-req", getPageContext());
new stale.Early().f(true);
new stale.Runner().run(closure);
java.endRequest("early-req");
java.stop();
recorded = {"Early": crcOf(early), "Maker": crcOf(maker)};
fileWrite(early, "// a line more, every statement moves" & chr(10) & source);
fileWrite(maker, "// a line more, every statement moves" & chr(10) & makerSource);
for (name in ["Early", "Maker"]) {
    path = root & "/src/" & name & ".cfc";
    label = "edited before the first report / " & name & ": ";
    check(java.fileHits(path).crc32 == recorded[name], label & "fileHits().crc32 " & java.fileHits(path).crc32 & " is the one of the recording " & recorded[name]);
    check(typeOf(cov, path, "") == "lucee.coverage.page", label & "lines() throws, got " & typeOf(cov, path, ""));
    check(serializeJSON(cov.getBranchesNotMeasured(path)) == '[{"line":1,"reason":"stale-source"}]', label & "stale-source: " & serializeJSON(cov.getBranchesNotMeasured(path)));
    check(arrayLen(cov.branches(path)) == 0, label & "branches() is []");
    check(typeOf(cov, path, "early-req") == "lucee.coverage.page", label & "the request's lines() throws, got " & typeOf(cov, path, "early-req"));
}
// back to what ran: not stale, and the answers are made from that source, not kept from the reads made while it was another one
fileWrite(early, source);
check(typeOf(cov, early, "") == "no error" && structKeyList(cov.lines(early)) == "1", "edited before the first report / reverted: lines() answers for the source that ran: " & (typeOf(cov, early, "") == "no error" ? serializeJSON(cov.lines(early)) : typeOf(cov, early, "")));
// a finished request keeps the CRC of what it ran, whatever recompile() drops and a later run records
again = root & "/src/Again.cfc";
fileWrite(again, source);
cov.begin();
java.beginRequest("again-req", getPageContext());
new stale.Again().f(true);
java.endRequest("again-req");
fileWrite(again, "// a line more, every statement moves" & chr(10) & source);
java.recompile(again);
new stale.Again().f(true);
java.stop();
check(typeOf(cov, again, "again-req") == "lucee.coverage.page", "recompiled after the request ended: its lines() throws, got " & typeOf(cov, again, "again-req"));
check(typeOf(cov, again, "") == "no error", "recompiled: the capture's lines() answers for the new source, got " & typeOf(cov, again, ""));
// a new capture records the new source
fileWrite(early, source & " // another");
cov.begin();
new stale.Early().f(true);
java.stop();
check(typeOf(cov, early, "") == "no error" && java.fileHits(early).crc32 == crcOf(early), "edited before the first report / a new start() records the source as it is now");
</cfscript>
