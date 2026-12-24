<cfscript>
// Runs the execution probe (cfml/ExecQuirks.cfc) in the scenario of the query string and prints one JSON object. See run.sh.
//   scenario=boot     the probe is the first thing the JVM does with the recorder: its answer, its cost, the cached call
//   scenario=live     a capture is running (a user file recorded); the probe runs inside it: nothing of it may reach the capture
//   scenario=stopped  a capture was stopped and not read yet; the probe runs: the frozen capture must be as it was
//   scenario=requests an explicit request of the user is open (beginRequest) while the probe runs
//   scenario=caps     capabilities().quirks as the probe makes it (cost of the first call, of the second), with no capture (the probe is the first thing that runs)
//   scenario=static   fx/StaticFx.cfc run inside a capture: the lines of its static block (static-before: the class was loaded, so its block ran, before the capture started)
//   scenario=force    run() twice with force (the cost of a run, not of a cache hit)
//   scenario=twice    capabilities() twice (a second instance too): equal structs, and the second call repeats no probe (the Java side hands back the very objects it kept)
//   scenario=concurrent  four threads make a Coverage and ask capabilities() at once, in a JVM that has probed nothing yet: one answer
header name="Content-Type" value="text/plain";
scenario = url.scenario ?: "boot";
probe = new luceecoverage.ExecQuirks();
out = {"scenario": scenario, "engine": server.lucee.version};
hasRecorder = true;
try {
    j = createObject("java", "io.github.xdecock.luceecoverage.Coverage");
    j.captureId();
} catch (any e) {
    hasRecorder = false;
}
out["recorder"] = hasRecorder;
function snapshot() {
    return {"entries": j.entries(), "dropped": j.droppedHits(), "requests": serializeJSON(j.requests()), "running": j.requestsRunning(), "capture": j.captureId()};
}
function timed(force) {
    var t = getTickCount("nano");
    var r = probe.run(force);
    r["ms"] = numberFormat((getTickCount("nano") - t) / 1000000, "0.00");
    return r;
}
if (scenario == "caps") {
    t = getTickCount("nano");
    cov = new luceecoverage.Coverage(root = getDirectoryFromPath(getCurrentTemplatePath()), mapping = "/execprobe", source = "fx");
    out["construct_ms"] = numberFormat((getTickCount("nano") - t) / 1000000, "0.00");
    t = getTickCount("nano"); caps = cov.capabilities(); out["capabilities1_ms"] = numberFormat((getTickCount("nano") - t) / 1000000, "0.00");
    t = getTickCount("nano"); cov.capabilities(); out["capabilities2_ms"] = numberFormat((getTickCount("nano") - t) / 1000000, "0.00");
    out["recorder"] = caps.recorder; out["quirks"] = caps.quirks; out["limits"] = caps.limits; out["pseudoConstructorLogged"] = caps.pseudoConstructorLogged;
    writeOutput(serializeJSON(out)); abort;
}
function canon(v) {
    if (isStruct(v)) { var o = []; for (var k in listSort(structKeyList(v), "text")) { o.append(k & "=" & canon(v[k])); } return "{" & arrayToList(o, ";") & "}"; }
    if (isArray(v)) { var a = []; for (var x in v) { a.append(canon(x)); } return "[" & arrayToList(a, ",") & "]"; }
    return isSimpleValue(v) ? toString(v) : serializeJSON(v);
}
function kept() {
    var id = createObject("java", "java.lang.System");
    var ex = createObject("java", "io.github.xdecock.luceecoverage.ExecQuirks").cached();
    var aq = createObject("java", "io.github.xdecock.luceecoverage.BranchAnalysis").astQuirks(getPageContext().getClass());
    return {"exec": isNull(ex) ? 0 : id.identityHashCode(ex), "ast": id.identityHashCode(aq)};
}
if (scenario == "twice") {
    cov = new luceecoverage.Coverage(root = getDirectoryFromPath(getCurrentTemplatePath()), mapping = "/execprobe", source = "fx");
    t = getTickCount("nano"); c1 = cov.capabilities(); out["first_ms"] = numberFormat((getTickCount("nano") - t) / 1000000, "0.00");
    k1 = kept();
    t = getTickCount("nano"); c2 = cov.capabilities(); out["second_ms"] = numberFormat((getTickCount("nano") - t) / 1000000, "0.00");
    k2 = kept();
    cov2 = new luceecoverage.Coverage(root = getDirectoryFromPath(getCurrentTemplatePath()), mapping = "/execprobe", source = "fx");
    t = getTickCount("nano"); c3 = cov2.capabilities(); out["otherInstance_ms"] = numberFormat((getTickCount("nano") - t) / 1000000, "0.00");
    k3 = kept();
    out["equal"] = canon(c1) == canon(c2) && canon(c1) == canon(c3);
    out["noSecondProbe"] = k1.exec == k2.exec && k1.ast == k2.ast && k1.exec == k3.exec && k1.ast == k3.ast;
    out["probed"] = k1.exec != 0;
    out["quirks"] = c1.quirks; out["astQuirks"] = c1.keyExists("astQuirks") ? c1.astQuirks : "none";
    writeOutput(serializeJSON(out)); abort;
}
if (scenario == "concurrent") {
    names = [];
    for (i = 1; i <= 4; i++) {
        n = "cap" & i; names.append(n);
        thread name=n index=i {
            try {
                c = new luceecoverage.Coverage(root = getDirectoryFromPath(getCurrentTemplatePath()), mapping = "/execprobe", source = "fx").capabilities();
                thread.answer = canon(c); thread.ok = true;
            } catch (any e) { thread.ok = false; thread.answer = e.message; }
        }
    }
    thread action="join" name=arrayToList(names) timeout=120000;
    answers = {};
    for (n in names) { answers[cfthread[n].answer] = true; }
    out["threads"] = arrayLen(names);
    out["ok"] = names.every(function(n) { return cfthread[n].ok; });
    out["distinctAnswers"] = structCount(answers);
    out["probedOnce"] = kept().exec != 0;
    
    writeOutput(serializeJSON(out)); abort;
}
if (scenario == "static" || scenario == "static-before" || scenario == "static-twice") {
    fxPath = getDirectoryFromPath(getCurrentTemplatePath()) & "fx/StaticFx.cfc";
    src = fileRead(fxPath);
    if (scenario == "static-before") { new fx.StaticFx().run(); }
    j.start();
    for (i = 1; i <= 3; i++) { o = new fx.StaticFx(); o.run(); fx.StaticFx::sf(); }
    j.stop();
    byLine = {};
    for (k in j.fileHits(fxPath).offsets) {
        ln = 1; for (c = 1; c <= int(k); c++) { if (mid(src, c, 1) == chr(10)) ln++; }
        byLine[ln] = (byLine[ln] ?: 0) + j.fileHits(fxPath).offsets[k];
    }
    out["lines"] = byLine;
    writeOutput(serializeJSON(out)); abort;
}
subject = expandPath("/luceecoverage") & "/ExecProbeSubject.cfc";
if (scenario == "boot") {
    out["first"] = timed(false);
    out["second"] = timed(false);
} else if (scenario == "force") {
    out["first"] = timed(false);
    out["forced1"] = timed(true);
    out["forced2"] = timed(true);
} else if (hasRecorder) {
    j.start();
    u = new User();
    u.work(5);
    if (scenario == "stopped") {
        j.stop();
    }
    if (scenario == "requests") {
        j.beginRequest("user-req", getPageContext());
        u.work(3);
    }
    out["before"] = snapshot();
    out["found"] = timed(false);
    out["after"] = snapshot();
    // the probe file is not in the capture: neither by path nor by class, in the global counters
    pf = j.fileHits(subject);
    hits = 0;
    for (k in pf.offsets) { hits += pf.offsets[k]; }
    out["probeFileHitsInCapture"] = hits;
    // where the growth of "entries" is from: the statements of the runner and of this page (they are the capture's, only the subject's are not)
    function hitFiles(file) { var n = 0; var o = j.fileHits(file).offsets; for (var k in o) { if (o[k] > 0) n++; } return n; }
    out["statementsHit"] = {"ExecQuirks.cfc": hitFiles(expandPath("/luceecoverage") & "/ExecQuirks.cfc"), "run.cfm": hitFiles(getCurrentTemplatePath()), "User.cfc": hitFiles(getDirectoryFromPath(getCurrentTemplatePath()) & "User.cfc")};
    out["userFileLines"] = serializeJSON(j.fileHits(getDirectoryFromPath(getCurrentTemplatePath()) & "User.cfc").offsets);
    if (scenario == "requests") {
        j.endRequest("user-req");
        out["userRequestFileHits"] = serializeJSON(j.requests());
    }
    // the capture goes on being recorded after the probe
    if (scenario == "live") {
        u.work(2);
        out["userAfterProbe"] = serializeJSON(j.fileHits(getDirectoryFromPath(getCurrentTemplatePath()) & "User.cfc").offsets);
    }
} else {
    out["found"] = timed(false);
}
writeOutput(serializeJSON(out));
</cfscript>
