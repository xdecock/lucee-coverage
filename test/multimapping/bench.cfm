<cfscript>
// Time of Coverage.measure() on a few hundred files, to compare cfml folders (see run.sh, PAGE=bench.cfm): every file is loaded through /genA only.
header name="Content-Type" value="text/plain";
j = createObject("java", "io.github.xdecock.luceecoverage.Coverage");
root = expandPath("/");
n = val(url.files ?: 300);
for (i = 1; i <= n; i++) {
    fileWrite(root & "gen/F#i#.cfc", "component {" & chr(10) & "function a() { var x = #i#; if (x > 1) { x++; } return x; }" & chr(10) & "function b() { return 1; }" & chr(10) & "}");
}
cov = new luceecoverage.Coverage(root = root, mapping = "/genA", source = "gen");
cov.begin();
for (i = 1; i <= n; i += 2) {
    createObject("component", "genA.F#i#").a();
    if (structKeyExists(url, "both")) createObject("component", "gen.F#i#").a();
}
j.stop();
times = [];
for (r = 1; r <= 5; r++) {
    t = getTickCount();
    m = cov.measure();
    arrayAppend(times, getTickCount() - t);
}
writeOutput(n & " files, measured " & arrayLen(m.files) & ", skipped " & arrayLen(m.skipped) & ", merged " & arrayLen(m.files.filter(function(f) { return structKeyExists(f, "mappings"); })) & "; measure() ms per run (the first compiles): " & arrayToList(times) & chr(10));
</cfscript>
