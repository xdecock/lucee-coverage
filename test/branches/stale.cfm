<cfscript>
// The stale-source rule (contract v2 4.7): when the CRC-32 of the file on disk is not the one of the recording, lines() throws lucee.coverage.page,
// branches() and partialLines() are [], getBranchesNotMeasured() is [{line: 1, reason: "stale-source"}] and fileHits() answers (the current compile's
// offsets and the recording's crc32, which the consumer compares). An unchanged file answers as before. Global instance, forRequest( id ) and the trailing id,
// with the Java and the CFML analysis. Prints PASS/FAIL lines (see stale.sh).
header name="Content-Type" value="text/plain";
function check(ok, what) { writeOutput((ok ? "PASS" : "FAIL") & ": " & what & chr(10)); }
function analysisKept(p) { return structKeyExists(variables.analysed, arguments.p); }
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
// report() and measure() do not map recorded offsets onto another source: the file is skipped, and says why
function skippedReason(result, name) { for (var s in result.skipped) if (s.file == "src/" & name & ".cfc") return s.reason; return ""; }
function listed(result, name) { for (var f in result.files) if (f.file == "src/" & name & ".cfc") return true; return false; }
measured = cov.measure();
for (name in ["Early", "Maker"]) {
    reason = skippedReason(measured, name);
    check(!listed(measured, name) && findNoCase(recorded[name], reason) && findNoCase("not the one that was recorded", reason), "measure() skips the edited " & name & " with both CRCs: " & reason);
}
measured = cov.forRequest("early-req").measure();
check(!listed(measured, "Early") && findNoCase(recorded.Early, skippedReason(measured, "Early")), "the request's measure() skips it too: " & skippedReason(measured, "Early"));
summary = cov.report(root & "/out");
check(findNoCase("SKIPPED src/Early.cfc", fileRead(root & "/out/summary.txt")), "report() says it was skipped");
// an export whose source could not be read at the recording (crc32 "")
fileWrite(root & "/export.json", serializeJSON({"version": 1, "files": {"src/Early.cfc": {"path": early, "crc32": "", "offsets": {}}}}));
cov.reportFromOffsets(root & "/export.json", root & "/out-export");
text = fileRead(root & "/out-export/summary.txt");
check(findNoCase("the export has none: the file could not be read", text), "reportFromOffsets(): an empty crc32 is said as lines() says it: " & text);
// back to what ran: not stale, and the answers are made from that source, not kept from the reads made while it was another one
fileWrite(early, source);
check(typeOf(cov, early, "") == "no error" && structKeyList(cov.lines(early)) == "1", "edited before the first report / reverted: lines() answers for the source that ran: " & (typeOf(cov, early, "") == "no error" ? serializeJSON(cov.lines(early)) : typeOf(cov, early, "")));
// recompile() drops what a finished request held for the file, the CRC with it: it reads 0 on the new source, and is not stale
again = root & "/src/Again.cfc";
fileWrite(again, source);
cov.begin();
java.beginRequest("again-req", getPageContext());
new stale.Again().f(true);
java.endRequest("again-req");
fileWrite(again, "// a line more, every statement moves" & chr(10) & source);
java.recompile(again);
new stale.Again().f(true);
check(typeOf(cov, again, "again-req") == "no error" && arraySum(structValueArray(cov.lines(again, "again-req"))) == 0, "recompiled after the request ended: its lines() are all 0, got " & (typeOf(cov, again, "again-req") == "no error" ? serializeJSON(cov.lines(again, "again-req")) : typeOf(cov, again, "again-req")));
// a request that ends after the recompile, before the file runs again, brings no old CRC back
java.beginRequest("open-req", getPageContext());
new stale.Again().f(true);
fileWrite(again, "// two lines more" & chr(10) & "//" & chr(10) & source);
java.recompile(again);
java.endRequest("open-req");
new stale.Again().f(true);
check(typeOf(cov, again, "") == "no error" && java.fileHits(again).crc32 == crcOf(again), "a request ending after recompile(): lines() answers for the new source, got " & typeOf(cov, again, ""));
java.stop();
check(typeOf(cov, again, "") == "no error", "recompiled: the capture's lines() answers for the new source, got " & typeOf(cov, again, ""));
// A file that ran and was then left with nothing to execute is stale too: the page compiled now logs nothing, the recording had statements.
empties = {"Emptied.cfm": "", "Commented.cfm": "<!--- nothing left --->", "Bare.cfc": "component {}"};
fileWrite(root & "/src/Emptied.cfm", "<cfset a = 1>");
fileWrite(root & "/src/Commented.cfm", "<cfset a = 1>");
fileWrite(root & "/src/Bare.cfc", source);
cov = new luceecoverage.Coverage(root = root, mapping = "/stale", source = "src");
cov.begin();
include "/stale/Emptied.cfm";
include "/stale/Commented.cfm";
new stale.Bare().f(true);
java.stop();
for (file in empties) fileWrite(root & "/src/" & file, empties[file]);
pagePoolClear();
measured = cov.measure();
for (file in empties) {
    path = root & "/src/" & file;
    label = "nothing left to execute / " & file & " (instrumented " & java.fileHits(path).instrumented & "): ";
    check(typeOf(cov, path, "") == "lucee.coverage.page", label & "lines() throws, got " & typeOf(cov, path, ""));
    check(serializeJSON(cov.getBranchesNotMeasured(path)) == '[{"line":1,"reason":"stale-source"}]', label & "stale-source: " & serializeJSON(cov.getBranchesNotMeasured(path)));
    check(!arrayLen(measured.files.filter(function(f) { return f.file == "src/" & file; })) && arrayLen(measured.skipped.filter(function(s) { return s.file == "src/" & file; })) == 1, label & "measure() skips it");
}
// the analysis of a stale file is kept, and made again once the file changes: put back, it answers
kept = root & "/src/Kept.cfc";
fileWrite(kept, source);
cov = new luceecoverage.Coverage(root = root, mapping = "/stale", source = "src");
cov.analysisKept = analysisKept; // a function of the template, not a closure: it reads the variables of the component it is put in
cov.begin();
new stale.Kept().f(true);
java.stop();
canonical = replace(createObject("java", "java.io.File").init(kept).getCanonicalPath(), "\", "/", "all");
fileWrite(kept, source & " // edited");
check(typeOf(cov, kept, "") == "lucee.coverage.page" && cov.analysisKept(canonical), "a stale file's analysis is kept, not made again by each call");
fileWrite(kept, source);
check(typeOf(cov, kept, "") == "no error" && arrayLen(cov.getBranchesNotMeasured(kept)) == 0, "a stale file put back as it was answers again, got " & typeOf(cov, kept, ""));
// a file that did not compile when asked about answers once it is restored, in the same capture
fileWrite(kept, "component { function f( }");
pagePoolClear();
cov.begin();
check(typeOf(cov, kept, "") == "lucee.coverage.page", "a file that does not compile: lines() throws");
fileWrite(kept, source);
pagePoolClear();
check(typeOf(cov, kept, "") == "no error" && arrayLen(cov.getBranchesNotMeasured(kept)) == 0, "restored, it answers: " & typeOf(cov, kept, ""));
java.stop();
// a new capture records the new source
fileWrite(early, source & " // another");
cov.begin();
new stale.Early().f(true);
java.stop();
check(typeOf(cov, early, "") == "no error" && java.fileHits(early).crc32 == crcOf(early), "edited before the first report / a new start() records the source as it is now");
</cfscript>
