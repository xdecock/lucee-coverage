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
    include "/fixture/ascii.cfm";
    include "/fixture/bom.cfm";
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
// The export reported again by this engine: its branches are analysed where it reads a file with the recorded charset. The second export says
// that server.cfm was recorded as UTF-8 (a report made on a server with another template charset): that file alone is left out of them.
function reportedAgain(label, data) {
    fileWrite(getTempDirectory() & label & ".json", serializeJSON(data), "utf-8");
    var result = coverage.reportFromOffsets(getTempDirectory() & label & ".json", getTempDirectory() & label, true);
    var left = (result.branches.unanalysed ?: []).map(function(f) { return " " & f.file & " (" & f.reason & ")"; }).toList("");
    writeOutput(label & ": files=" & result.files & " branches not analysed:" & left & chr(10));
}
data = deserializeJSON(fileRead(url.out & "/offsets.json", "utf-8"));
reportedAgain("same", data);
for (name in data.files) {
    if (right(name, 10) == "server.cfm") structDelete(data.files[name], "charset");
}
reportedAgain("other", data);
</cfscript>
