<cfscript>
// Explicit pair: the caller begins and ends a request by id (what TestBox would do per spec or bundle). who A and B run at the same time.
header name="Content-Type" value="text/plain";
who = url.who;
st = server.pr;
w = new app.Work();
st.cov.beginRequest("ex-" & who);
try {
    if (who == "A") { w.alpha(); w.alpha(); w.gamma(4); } else { w.beta(); w.gamma(2); }
    st.overlap.incrementAndGet();
    waited = 0;
    while (st.overlap.get() < 2 && waited < 20000) { sleep(20); waited += 20; }
    // overlap: both are open here
    if (who == "A") { w.gamma(1); }
    running = st.cov.requestsRunning();
} finally {
    rep = st.cov.endRequest("ex-" & who);
}
writeOutput("done " & who & " running=" & running);
</cfscript>
