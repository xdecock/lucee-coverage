<cfscript>
// Starts one capture for the whole run (the point of per-request coverage: no start() between the requests) and switches the automatic mode on.
setting requesttimeout=60;
header name="Content-Type" value="text/plain";
server.pr = {"cov": new luceecoverage.Coverage(root = expandPath("/"), mapping = "/app", source = "src", level = "full"), "arrived": createObject("java", "java.util.concurrent.atomic.AtomicInteger"), "overlap": createObject("java", "java.util.concurrent.atomic.AtomicInteger"), "ids": {}, "seen": {}};
// the recorder is started directly: begin() of level "full" starts a preparation thread that only the request that began can join
createObject("java", "io.github.xdecock.luceecoverage.Coverage").start();
server.pr.cov.perRequestAuto(true);
writeOutput("capabilities " & serializeJSON({"perRequest": server.pr.cov.capabilities().perRequest, "perRequestAuto": server.pr.cov.capabilities().perRequestAuto, "expressions": server.pr.cov.capabilities().expressions}));
</cfscript>
