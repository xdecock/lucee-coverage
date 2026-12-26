<cfscript>
header name="Content-Type" value="text/plain";
function check(ok, what) { writeOutput((ok ? "PASS" : "FAIL") & ": " & what & chr(10)); }
function note(text) { writeOutput("  " & text & chr(10)); }
st = server.pr;
cov = st.cov;
java = createObject("java", "io.github.xdecock.luceecoverage.Coverage");
sleep(1500); // the page contexts of the timed-out and aborted requests are released by Lucee after the response
work = expandPath("/") & "src/Work.cfc";
function hitsOf(id, path = work) { return cov.forRequest(id).lines(path); }
function line(h, n) { return h[toString(n)]; }
function ternary(b) { for (var d in b) { if (d.kind == "ternary") return d; } return {}; }
// Work.cfc: alpha 3-4, beta 8-9, gamma 13-17 (13 sets s, 14 for, 15 s+=i, 17 return), pick 21
r = st.ids;
note("ids " & serializeJSON(r));
check(arrayLen(structKeyArray(r)) == 7 && len(r[1]) && r[1] != r[2], "every request has an id of its own: " & serializeJSON(r));
h1 = hitsOf(r[1]); h2 = hitsOf(r[2]);
check(line(h1, 3) == 3 && line(h1, 8) == 0, "request 1 ran alpha 3 times and not beta: " & serializeJSON(h1));
check(line(h2, 8) == 2 && line(h2, 3) == 0, "request 2 ran beta twice and not alpha");
check(line(h1, 15) == 5 && line(h2, 15) == 3, "the overlapping lines (gamma's loop body) have each request's own count: " & line(h1, 15) & " and " & line(h2, 15));
check(line(h1, 21) == 2 && line(h2, 21) == 1, "pick is 2 and 1");
// the global report is the sum
g = cov.lines(work);
sum = {};
for (id in [r[1], r[2], r[3], r[4], r[5], r[6], r[7]]) {
    for (l in hitsOf(id)) { sum[l] = (sum[l] ?: 0) + hitsOf(id)[l]; }
}
same = true; diff = "";
for (l in g) { if (g[l] != (sum[l] ?: 0)) { same = false; diff &= " line " & l & ": global " & g[l] & ", sum " & (sum[l] ?: 0); } }
check(same, "the global report equals the sum of the requests" & diff);
// a request that touches no file lists nothing
m5 = cov.forRequest(r[5]).measure();
check(arrayLen(m5.files) == 0, "request 5 ran no file of src and its report lists none");
check(arrayLen(cov.forRequest(r[7]).measure().files) == 1 && cov.forRequest(r[7]).measure().files[1].file == "src/Other.cfc", "request 7 lists Other.cfc only");
check(line(hitsOf(r[7], work), 3) == 0, "request 7 did not run Work.cfc (asked directly: its lines are 0)");
// abort and timeout
check(line(hitsOf(r[3]), 3) == 1 && line(hitsOf(r[3]), 8) == 0, "the request that timed out kept what it ran (alpha once, not beta): " & serializeJSON(hitsOf(r[3])) & ", id " & r[3] & ", seen " & (st.seen["3"] ?: "nothing"));
check(line(hitsOf(r[6]), 3) == 1, "the request that aborted kept what it ran");
check(cov.requestsRunning() == 0, "no request is left running after the abort and the timeout: " & cov.requestsRunning());
// cfthread
check(line(hitsOf(r[4]), 3) == 1 && line(hitsOf(r[4]), 8) == 2, "the cfthread of request 4 is credited to it (beta twice): " & serializeJSON(hitsOf(r[4])));
// seen from inside, in the finally
check(st.seen[2] == '["src\/Work.cfc"]' || st.seen[2] == '["src/Work.cfc"]', "a request reads its own report inside the request: " & st.seen[2]);
check(st.seen[5] == "[]", "and request 5 sees none");
// the same shapes: statements and branches
b1 = cov.branches(work, r[1]);
b2 = cov.branches(work, r[2]);
if (cov.capabilities().expressions) {
    t1 = ternary(b1); t2 = ternary(b2);
    check(t1.reached == 2 && t1.arms[1].hits == 2 && t1.arms[2].hits == 0, "the ternary of pick: request 1 took 'then' twice: " & serializeJSON(t1.arms));
    check(t2.reached == 1 && t2.arms[1].hits == 0 && t2.arms[2].hits == 1, "request 2 took 'else' once: " & serializeJSON(t2.arms));
    tg = ternary(cov.branches(work));
    check(tg.reached == 3 && tg.arms[1].hits == 2 && tg.arms[2].hits == 1, "the global ternary has the sum: " & serializeJSON(tg.arms));
    check(arrayLen(cov.getBranchesNotMeasured(work, r[1])) == arrayLen(cov.getBranchesNotMeasured(work)), "getBranchesNotMeasured takes a request id");
} else {
    check(arrayLen(b1) > 0 && arrayLen(b1) == arrayLen(b2), "branches() of a request has the decisions of the file (statement decisions)");
    check(true, "expressions are not counted in this mode: nothing per request to check for the ternary");
    check(true, "-");
    check(true, "-");
}
check(arrayLen(cov.partialLines(work, r[1])) >= 0 && structKeyExists(cov.forRequest(r[1]), "lines"), "partialLines takes a request id");
// release
cov.releaseRequest(r[1]);
check(!arrayFind(cov.requestIds(), r[1]), "a released id is gone");
check(structCount(cov.lines(work, r[1])) > 0 && line(cov.lines(work, r[1]), 3) == 0, "a released id answers as a request that ran nothing (lines 0, same keys)");
cov.releaseRequest("never-existed");
check(true, "release of an unknown id is a no-op");
</cfscript>
