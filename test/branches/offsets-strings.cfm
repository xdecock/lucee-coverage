<cfscript>
// reportFromOffsets() where this JVM counts no jump: an export that has jumps was recorded with the agent's "expressions", so the
// expressions Lucee evaluates from a string are listed as not measured, as in the run that wrote it (see run.sh).
header name="Content-Type" value="text/plain";
root = getTempDirectory() & "offsets-strings-" & createUUID() & "/";
directoryCreate(root & "src", true);
fileWrite(root & "src/plain.cfm", '<cfset x = 1>');
fileWrite(root & "src/loop.cfm", '<cfset i = 0>#chr(10)#<cfloop condition="i lt 2 and i gt -1">#chr(10)#<cfset i++>#chr(10)#</cfloop>');
coverage = new luceecoverage.Coverage(root = root, mapping = "/fixture", source = "src");
for (withJumps in [true, false]) {
    files = {
        "src/plain.cfm": {"path": root & "src/plain.cfm", "offsets": {"0": 1}},
        "src/loop.cfm": {"path": root & "src/loop.cfm", "offsets": {"0": 1}}
    };
    if (withJumps) files["src/plain.cfm"]["jumps"] = [];
    fileWrite(root & "offsets.json", serializeJSON({"version": 1, "files": files}));
    coverage.reportFromOffsets(root & "offsets.json", root & "report", true);
    measured = coverage.filesFromOffsets(root & "offsets.json");
    coverage.analyzeBranches(measured);
    found = [];
    for (file in measured) {
        for (entry in file.expressionUnmeasured ?: []) {
            if (entry.reason == "string-expression") found.append(file.file & ":" & entry.line);
        }
    }
    writeOutput((withJumps ? "export with jumps: " : "export without jumps: ") & (arrayLen(found) ? arrayToList(found) : "none") & chr(10));
}
directoryDelete(root, true);
</cfscript>
