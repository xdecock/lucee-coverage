<cfscript>
header name="Content-Type" value="text/plain";
function check(ok, what) { writeOutput((ok ? "PASS" : "FAIL") & ": " & what & chr(10)); }
cov = server.pr.cov;
java = createObject("java", "io.github.xdecock.luceecoverage.Coverage");
work = expandPath("/") & "src/Work.cfc";
// before stop(), the automatic mode off: what an internalRequest runs on the thread of an explicit request is that request's, statements and jumps alike
cov.beginRequest("nested");
// before Lucee 6 the function is _internalRequest
if (val(listFirst(server.lucee.version, ".")) lt 6) {
    _internalRequest(template = "/nested.cfm");
} else {
    internalRequest(template = "/nested.cfm");
}
cov.endRequest("nested");
java.stop();
n = cov.lines(work, "nested");
check(n["21"] == 1, "the statements of a nested internalRequest are the explicit request's: line 21 is " & n["21"]);
t = {};
for (d in cov.branches(work, "nested")) { if (d.kind == "ternary") t = d; }
check(!cov.capabilities().expressions || (t.reached == 1 && t.arms[1].hits == 1), "and so are its jumps: " & serializeJSON(t.arms ?: []));
cov.releaseRequest("nested");
a = cov.forRequest("ex-A").lines(work);
b = cov.forRequest("ex-B").lines(work);
check(a["3"] == 2 && a["8"] == 0 && a["15"] == 5, "explicit request A: alpha twice, gamma(4) then gamma(1): " & serializeJSON(a));
check(b["8"] == 1 && b["3"] == 0 && b["15"] == 2, "explicit request B: beta once, gamma(2)");
check(arrayLen(cov.forRequest("ex-A").measure().files) == 1, "the report of A lists the one file it ran");
// expired / unknown id: an empty report with the instrumented flags, not an error
empty = cov.forRequest("expired-or-unknown").measure();
check(arrayLen(empty.files) == 0, "an unknown id has an empty report (lists nothing)");
check(cov.forRequest("expired-or-unknown").lines(work)["3"] == 0, "its lines() are 0 and have the keys of the file");
// asking about unknown ids keeps nothing per id: the same shared scope answers, and a released id's scope is let go
cov.forRequest("unknown-1").sharedMarker = true;
check(structKeyExists(cov.forRequest("unknown-2"), "sharedMarker"), "unknown ids share one scope (none is kept per id)");
check(!java.endRequest("expired-or-unknown"), "endRequest of an unknown id is not an error (it says false)");
// the global report adds the requests of the earlier stage (the automatic ones) and these two
g = cov.lines(work);
check(g["3"] >= 2 + 0, "the global counters include the explicit requests: line 3 is " & g["3"]);
// fileHits() is the capture's: not answered for a request
refused = false;
try { cov.forRequest("ex-A").fileHits(work); } catch (lucee.coverage.requests e) { refused = true; }
check(refused, "fileHits() of a request is refused, not answered with the figures of the capture");
// recompile() reaches a request report that was already read
if (cov.capabilities().recompile) {
    cov.recompile(work);
    check(cov.forRequest("ex-A").lines(work)["3"] == 0, "after recompile() the report of A no longer shows the old figures");
}
cov.releaseRequest("ex-A"); cov.releaseRequest("ex-B");
check(!arrayFind(cov.requestIds(), "ex-A"), "released");
// forRequest() of one Coverage from several threads, while others release ids: each gets the report of its own id
failures = createObject("java", "java.util.concurrent.ConcurrentLinkedQueue").init();
names = [];
for (t = 1; t <= 8; t++) {
    names.append("forRequest-" & t);
    thread name="forRequest-#t#" action="run" t=t cov=cov java=java failures=failures {
        for (var i = 1; i <= 150; i++) {
            try {
                var id = "r-" & attributes.t & "-" & i;
                attributes.java.beginRequest(id, getPageContext());
                attributes.java.endRequest(id);
                var got = attributes.cov.forRequest(id).getRequestId();
                if (got != id) attributes.failures.add("asked " & id & ", got " & got);
                attributes.cov.releaseRequest(id);
            } catch (any e) {
                attributes.failures.add(e.message);
            }
        }
    }
}
thread action="join" name="#arrayToList(names)#" timeout=300000;
check(failures.size() == 0, "forRequest() from several threads at once: " & failures.size() & " failures, first: " & (failures.size() ? failures.peek() : "none"));
// forRequest() and releaseRequest() take turns under one lock (Lucee 6.1, docs/usage.md#troubleshooting): while a thread holds it, they wait
function waitsForTheLock(required string name, required any call) {
    var state = createObject("java", "java.util.concurrent.atomic.AtomicInteger").init(); // 1: the lock is held, 2: it is about to be let go
    thread name=name action="run" state=state {
        lock name="luceecoverage.scopes" type="exclusive" timeout="30" { attributes.state.set(1); sleep(1000); attributes.state.set(2); }
    }
    for (var waited = 0; state.get() == 0 && waited < 20000; waited += 10) sleep(10);
    arguments.call();
    var seen = state.get();
    thread action="join" name=arguments.name;
    return seen == 2;
}
check(waitsForTheLock("holds-1", function() { cov.forRequest("expired-or-unknown"); }), "forRequest() waits for the lock");
check(waitsForTheLock("holds-2", function() { cov.releaseRequest("never-existed"); }), "releaseRequest() waits for the lock");
// a second begin of an id still running is refused, and a request begun and never ended is folded when the page context is released (see run.sh)
</cfscript>
