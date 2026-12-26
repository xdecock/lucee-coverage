<cfscript>
// Read after threads.cfm answered. Work.cfc: line 3 is alpha (the request), 8 beta (the thread that outlives it), 15 gamma's loop body (the forever thread).
header name="Content-Type" value="text/plain";
function check(ok, what) { writeOutput((ok ? "PASS" : "FAIL") & ": " & what & chr(10)); }
cov = server.pr.cov;
work = expandPath("/") & "src/Work.cfc";
// a new instance each time: one keeps the global figures of a capture it has read
function global() { return new luceecoverage.Coverage(root = expandPath("/"), mapping = "/app", source = "src", level = "full").lines(work); }
sleep(3000); // the late thread is done, the other one is not
r = cov.lines(work, "bg");
g = global();
check(cov.requestsRunning() == 0, "no request waits for the threads it did not join: " & cov.requestsRunning());
check(r["3"] == 1 && r["8"] == 1, "what a thread ran after its request was over is credited to it: " & serializeJSON(r));
check(r["15"] > 0 && g["15"] >= r["15"], "the thread still running is in the request's figures and in the global ones: " & r["15"] & " and " & g["15"]);
check(cov.requestThreadsRunning("bg") == 1 && cov.threadsRunning() == 1, "one thread is still running: " & cov.requestThreadsRunning("bg") & " of " & cov.threadsRunning());
cov.withThreads(false);
without = cov.lines(work, "bg");
cov.withThreads(true);
check(without["15"] == 0 && without["8"] == 1, "withThreads(false) leaves out what the running thread counted, not what ended: " & serializeJSON(without));
createObject("java", "io.github.xdecock.luceecoverage.Coverage").start(); // begin() would start a preparation thread too
sleep(1000);
after = global();
check(after["15"] > 0 && after["3"] == 0, "a new capture sees the thread that was already running: " & serializeJSON(after));
check(cov.threadsRunning() == 0, "and the thread is no longer one of an earlier request: " & cov.threadsRunning());
server.prStop = true;
</cfscript>
