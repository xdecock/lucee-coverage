<cfscript>
// Records the fixtures on any engine of the matrix and answers with offsets.json (see engines.sh).
header name="Content-Type" value="text/plain";
coverage = new luceecoverage.Coverage(root = expandPath("/"), mapping = "/fixture", source = "src");
coverage.begin();
include "record.cfm";
out = getTempDirectory() & "branches-" & createUUID();
coverage.report(out, true);
writeOutput(fileRead(out & "/offsets.json"));
</cfscript>
