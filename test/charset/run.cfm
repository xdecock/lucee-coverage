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
    include "/fixture/marked.cfm";
    include "/fixture/decided.cfm";
    new fixture.Decided().f("z");
    script = new fixture.Script();
    script.f();
    script.g();
}
coverage.report(url.out, true);
include "dump.cfm";
writeDecisions(coverage, url.out);
function listed(lines) {
    var numbers = structKeyArray(lines).sort("numeric");
    return numbers.map(function(n) { return " " & n & "=" & lines[n]; }).toList("");
}
for (name in ["Decided.cfc", "Script.cfc", "decided.cfm", "declared.cfm", "marked.cfm", "server.cfm"]) {
    writeOutput(name & ":" & listed(coverage.lines(root & "src/" & name)) & chr(10));
}
// the recorder's own call reads the file the same way
for (name in ["declared.cfm", "server.cfm"]) {
    hits = coverage.fileHits(root & "src/" & name);
    writeOutput("fileHits " & name & " " & (hits.charset ?: "UTF-8") & ":" & listed(hits.lines) & chr(10));
}
// The export reported again by this engine. The second export says that server.cfm was recorded as UTF-8 (a report made on a server with another
// template charset): it is analysed with that charset. The third one has a file that does not parse with the recorded charset: it is left out, by
// its own name. No copy of a source stays behind.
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
broken = {"files": {"broken/Broken.cfc": {"path": root & "broken/Broken.cfc", "offsets": {"0": 1}, "charset": "ISO-8859-15"}}};
fileWrite(getTempDirectory() & "broken.json", serializeJSON(broken));
files = coverage.filesFromOffsets(getTempDirectory() & "broken.json");
unanalysed = coverage.analyzeBranches(files);
reason = arrayLen(unanalysed) ? unanalysed[1].reason : "";
writeOutput("broken: " & (arrayLen(unanalysed) ? unanalysed[1].file : "analysed") & " says recorded " & (findNoCase("recorded as ISO-8859-15", reason) > 0)
    & " names a copy " & (findNoCase("luceecoverage-charset", reason) > 0) & chr(10));
writeOutput("copies left " & arrayLen(directoryList(getTempDirectory(), false, "name", "luceecoverage-charset-*")) & chr(10));
</cfscript>
