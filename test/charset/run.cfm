<cfscript>
// Records sources that are not read as UTF-8 and answers with what each line ran, then writes the reports and offsets.json (see run.sh).
setting showDebugOutput = false;
header name="Content-Type" value="text/plain; charset=utf-8";
root = getDirectoryFromPath(getCurrentTemplatePath());
coverage = new luceecoverage.Coverage(root = root, mapping = "/fixture", source = "src", level = "full");
coverage.begin();
savecontent variable="discard" {
    include "/fixture/declared.cfm";
    include "/fixture/server.cfm";
    script = new fixture.Script();
    script.f();
    script.g();
}
coverage.report(url.out, true);
function listed(lines) {
    var numbers = structKeyArray(lines).sort("numeric");
    return numbers.map(function(n) { return " " & n & "=" & lines[n]; }).toList("");
}
for (name in ["Script.cfc", "declared.cfm", "server.cfm"]) {
    writeOutput(name & ":" & listed(coverage.lines(root & "src/" & name)) & chr(10));
}
// the recorder's own call reads the file the same way
for (name in ["declared.cfm", "server.cfm"]) {
    hits = coverage.fileHits(root & "src/" & name);
    writeOutput("fileHits " & name & " " & (hits.charset ?: "UTF-8") & ":" & listed(hits.lines) & chr(10));
}
</cfscript>
