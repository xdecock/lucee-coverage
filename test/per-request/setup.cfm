<cfscript>
// Starts one capture for the whole run (the point of per-request coverage: no start() between the requests) and switches the automatic mode on.
setting requesttimeout=60;
header name="Content-Type" value="text/plain";
server.pr = {"cov": new luceecoverage.Coverage(root = expandPath("/"), mapping = "/app", source = "src", level = "full"), "arrived": createObject("java", "java.util.concurrent.atomic.AtomicInteger"), "overlap": createObject("java", "java.util.concurrent.atomic.AtomicInteger"), "ids": {}, "seen": {}};
// the recorder is started directly: begin() of level "full" starts a preparation thread that only the request that began can join
createObject("java", "io.github.xdecock.luceecoverage.Coverage").start();
// Lucee 6.1 only: a Java method called for the first time by several requests at once can fail there (docs/usage.md#troubleshooting). The requests of
// work.cfm read their reports at the same time, so the calls they make are made here first, by this request alone. Other engines run without this.
if (listFirst(server.lucee.version, ".") == 6 && listGetAt(server.lucee.version, 2, ".") == 1) {
    server.pr.cov.beginRequest("warm-up");
    new app.Other().one();
    server.pr.cov.currentRequest();
    server.pr.cov.endRequest("warm-up").measure();
    server.pr.cov.releaseRequest("warm-up");
    warm = createObject("java", "java.util.concurrent.atomic.AtomicInteger");
    warm.incrementAndGet();
    warm.get();
}
server.pr.cov.perRequestAuto(true);
writeOutput("capabilities " & serializeJSON({"perRequest": server.pr.cov.capabilities().perRequest, "perRequestAuto": server.pr.cov.capabilities().perRequestAuto, "expressions": server.pr.cov.capabilities().expressions}));
</cfscript>
