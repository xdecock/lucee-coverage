<cfscript>
// An explicit request that joins neither of its threads: one that is still running when the request is over, one that stays in the background (until
// check-threads.cfm stops it, or two minutes at most).
header name="Content-Type" value="text/plain";
server.prStop = false;
createObject("java", "io.github.xdecock.luceecoverage.Coverage").start(); // check-explicit.cfm stopped the recording
w = new app.Work();
server.pr.cov.beginRequest("bg");
w.alpha();
thread name="late#createUUID()#" w=w { sleep(1500); attributes.w.beta(); }
thread name="forever#createUUID()#" w=w {
    var until = getTickCount() + 120000;
    while (!server.prStop && getTickCount() < until) {
        attributes.w.gamma(1);
        sleep(50);
    }
}
sleep(500);
server.pr.cov.endRequest("bg");
writeOutput("started");
</cfscript>
