<cfscript>
// One request of the automatic mode. who: 1 and 2 overlap (they wait for each other half way), 3 times out, 4 starts a cfthread, 5 touches no file of src,
// 6 aborts, 7 calls a file the others do not (Other.cfc).
header name="Content-Type" value="text/plain";
who = url.who;
st = server.pr;
st.ids[who] = st.cov.currentRequest();
w = new app.Work();
function meet(n) {
    st.arrived.incrementAndGet();
    var waited = 0;
    while (st.arrived.get() < n && waited < 20000) { sleep(20); waited += 20; }
}
try {
    switch (who) {
        case 1:
            w.alpha(); w.alpha(); w.alpha();
            meet(2);
            w.gamma(5);
            w.pick(true); w.pick(true);
            break;
        case 2:
            w.beta(); w.beta();
            meet(2);
            w.gamma(3);
            w.pick(false);
            break;
        case 3:
            w.alpha();
            setting requesttimeout=1; // after alpha: the limit counts from the start of the request, a slow start would end it before alpha
            sleep(60000); // the timeout ends it: Lucee may take well over a few seconds to do so on a slow host
            w.beta(); // never reached
            break;
        case 4:
            w.alpha();
            thread name="child#who#" w=w { attributes.w.beta(); attributes.w.beta(); }
            thread action="join" name="child#who#";
            break;
        case 5:
            writeOutput("nothing");
            break;
        case 6:
            w.alpha();
            abort;
        case 7:
            new app.Other().one();
            break;
    }
} finally {
    // what the request sees of itself, from inside it
    st.seen[who] = serializeJSON(st.cov.forRequest(st.ids[who]).measure().files.map(function(f) { return f.file; }));
}
writeOutput("done " & who);
</cfscript>
