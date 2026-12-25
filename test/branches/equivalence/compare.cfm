<cfscript>
// Runs the CFML analysis (Decisions, Expressions, ... : the reference) and the Java one (BranchAnalysis) on the same measured files and
// writes both answers, canonically, so that run.sh can diff them. ?corpus=branches|expressions|edge|testbox  [&nsc=1]  [&timing=1]
header name="Content-Type" value="text/plain; charset=utf-8";
setting requestTimeout=900;
corpus = url.corpus ?: "branches";
java = createObject("java", "io.github.xdecock.luceecoverage.Coverage");

function canon(v) {
    if (isNull(v)) return "null";
    if (isArray(v)) { var a = []; for (var i in v) a.append(canon(i)); return "[" & arrayToList(a, ",") & "]"; }
    if (isStruct(v)) {
        var keys = structKeyArray(v).sort("textnocase");
        var p = [];
        for (var k in keys) p.append(k & ":" & canon(v[k]));
        return "{" & arrayToList(p, ",") & "}";
    }
    if (isBoolean(v) && !isNumeric(v)) return v ? "true" : "false";
    return toString(v);
}

if (corpus == "traits") {
    // the words of capabilities().limits and .quirks: the rule of cfml/EngineTraits.cfc (the reference) and the one of analysis/EngineTraits.java, on a table of
    // builds (the boundaries 7.1.2.80 / 7.1.2.81, 7.1.2.129 / 7.1.2.130, 6.0 / 6.1, 7.0.0.294 / 296, 7.0.1.50 / 100, suffixes, unreadable versions)
    ref = new luceecoverage.EngineTraits();
    jt = createObject("java", "io.github.xdecock.luceecoverage.analysis.EngineTraits");
    versions = ["5.3.12.1", "5.4.8.2", "6.0.4.10", "6.1.0.0", "6.1.2.47", "6.2.9.4", "7.0.0.294-SNAPSHOT", "7.0.0.296", "7.0.0.395", "7.0.1.50", "7.0.1.100", "7.0.2.97", "7.0.6.10",
        "7.1.0.0-ALPHA", "7.1.2.9", "7.1.2.80", "7.1.2.81", "7.1.2.81-SNAPSHOT", "7.1.2.129", "7.1.2.130", "7.1.2.195", "7.1.10.0", "8.0.0.310", "9.0", "7", "unknown", "", "x.y.z", "7.1.2.x", server.lucee.version];
    different = 0; n = 0;
    for (v in versions) {
        for (canParse in [true, false]) {
            for (dup in [true, false]) {
                n++;
                a = canon(ref.limits(v, canParse, dup)); b = canon(jt.limits(v, canParse, dup));
                if (a != b) { different++; writeOutput("DIFFERENT limits " & v & " canParse=" & canParse & " dup=" & dup & " cfml=" & a & " java=" & b & chr(10)); }
            }
        }
        n++;
        a = canon(ref.quirks(v)); b = canon(jt.quirks(v));
        if (a != b) { different++; writeOutput("DIFFERENT quirks " & v & " cfml=" & a & " java=" & b & chr(10)); }
    }
    writeOutput("SUMMARY corpus=traits files=" & arrayLen(versions) & " decisions=" & n & " notMeasured=0 different=" & different & chr(10));
    abort;
}

if (corpus == "branches") {
    root = "/fx/branches/";
    cov = new luceecoverage.Coverage(root = root, mapping = "/fixture", source = "src");
    cov.begin();
    c = new fixture.Calc();  c.sign(5); c.sign(5); c.sign(-3);
    m = new fixture.Mix();   m.run("a", 2); m.run("b", 3); m.run("a", 1);
    e = new fixture.Edge();  e.run(1); e.run(7);
    d = new fixture.DoWhile(); d.count(1); d.count(3); d.maybe(false);
    savecontent variable="ignored" {
        url.n = 1; include "/fixture/tags.cfm";
        url.n = 3; include "/fixture/tags.cfm";
        include "/fixture/edge.cfm";
    }
} else if (corpus == "expressions") {
    root = "/fx/expressions/";
    include "/fexpr/record.cfm";
} else {
    // a folder of sources that is only loaded, not run: edge (in this repository) or testbox (a checkout given to run.sh)
    root = corpus == "edge" ? "/fx/edge/" : "/fx/tb/";
    cov = new luceecoverage.Coverage(root = root, mapping = "/tbsys", source = "system");
    cov.begin();
}
java.stop();

variants = {"cfml": new luceecoverage.Coverage(root = root, mapping = (corpus == "testbox" || corpus == "edge" ? "/tbsys" : "/fixture"), source = (corpus == "testbox" || corpus == "edge" ? "system" : "src"), analysis = "cfml"),
            "java": new luceecoverage.Coverage(root = root, mapping = (corpus == "testbox" || corpus == "edge" ? "/tbsys" : "/fixture"), source = (corpus == "testbox" || corpus == "edge" ? "system" : "src"), analysis = "java")};
out = {}; res = {};
times = {};
for (name in ["cfml", "java"]) {
    v = variants[name];
    measured = v.measure();
    t0 = getTickCount();
    unanalysed = v.analyzeBranches(measured.files);
    times[name] = getTickCount() - t0;
    // a second pass on fresh copies: the warm figure
    again = v.measure();
    t1 = getTickCount();
    v.analyzeBranches(again.files);
    times[name & "Warm"] = getTickCount() - t1;
    files = {};
    for (f in measured.files) files[f.file] = f;
    out[name] = {"files": files, "unanalysed": unanalysed, "skipped": measured.skipped};
}
fileCount = 0; decisionCount = 0; notMeasured = 0; different = 0;
names = structKeyArray(out.cfml.files).sort("text");
for (n in names) {
    fileCount++;
    a = canon(out.cfml.files[n]);
    b = canon(out.java.files[n] ?: "missing");
    decisionCount += arrayLen(out.cfml.files[n].branches ?: []);
    notMeasured += arrayLen(out.cfml.files[n].expressionUnmeasured ?: []);
    if (a != b) different++;
    writeOutput("== " & n & " analyzeBranches " & (a == b ? "same" : "DIFFERENT") & chr(10));
    if (a != b) writeOutput("cfml: " & a & chr(10) & "java: " & b & chr(10));
    // the API of one file
    for (name in ["cfml", "java"]) {
        try {
            api = {"lines": variants[name].lines(root & n), "branches": variants[name].branches(root & n), "notMeasured": variants[name].getBranchesNotMeasured(root & n), "partialLines": variants[name].partialLines(root & n)};
            res[name] = canon(api);
        } catch (any ex) {
            res[name] = "error " & ex.type;
        }
    }
    if (res.cfml != res.java) { different++; writeOutput("API DIFFERENT " & n & chr(10) & "cfml: " & res.cfml & chr(10) & "java: " & res.java & chr(10)); }
}
writeOutput("unanalysed: " & canon(out.cfml.unanalysed) & " | " & canon(out.java.unanalysed) & chr(10));
writeOutput("skipped: " & arrayLen(out.cfml.skipped) & " | " & arrayLen(out.java.skipped) & chr(10));
writeOutput("SUMMARY corpus=" & corpus & " files=" & fileCount & " decisions=" & decisionCount & " notMeasured=" & notMeasured & " different=" & different & chr(10));
if ((url.timing ?: "") == "1") writeOutput("TIMING ms " & serializeJSON(times) & chr(10));
</cfscript>
