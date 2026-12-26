<cfscript>
// Renders pages whose texts start with </ (see run.sh) and prints what each one wrote, "OUTPUT <page> <JSON>", and, where a recorder is there,
// the lines of the report, "LINES <file> line:hits,...". "ERROR ..." is a page that failed.
setting requesttimeout="120";
header name="Content-Type" value="text/plain";
recording = true;
try { createObject("java", "io.github.xdecock.luceecoverage.Coverage").captureId(); } catch (any e) { recording = false; }
if (recording) {
    cov = new luceecoverage.Coverage(root = getDirectoryFromPath(getCurrentTemplatePath()), mapping = "/fixture", source = "src");
    cov.begin();
}
function show(required string name, required any page) {
    var out = "";
    try {
        savecontent variable="out" { page(); }
        writeOutput("OUTPUT " & name & " " & serializeJSON(out) & chr(10));
    } catch (any e) {
        writeOutput("ERROR " & name & ": " & e.message & chr(10));
    }
}
for (name in ["shapes", "bare", "bareafter", "ends"]) {
    show(name & ".cfm", function() { include "src/#name#.cfm"; });
}
show("Tags.cfc", function() { var c = new fixture.Tags(); c.render(); writeOutput(c.silent()); });
show("Island.cfc", function() { writeOutput(new fixture.Island().render()); });
if (recording) {
    createObject("java", "io.github.xdecock.luceecoverage.Coverage").stop();
    measured = cov.measure();
    files = {};
    for (f in measured.files) files[f.file] = f.lines;
    names = structKeyArray(files);
    names.sort("text");
    for (name in names) {
        lines = structKeyArray(files[name]);
        lines.sort("numeric");
        writeOutput("LINES " & name & " " & lines.map(function(l) { return l & ":" & files[name][l]; }).toList() & chr(10));
    }
    for (s in measured.skipped) writeOutput("ERROR not measured: " & serializeJSON(s) & chr(10));
}
</cfscript>
