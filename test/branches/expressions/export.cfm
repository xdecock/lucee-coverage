<cfscript>
// Records the fixtures on any engine of the matrix, with the agent counting the jumps, and answers with offsets.json (see expressions-engines.sh).
header name="Content-Type" value="text/plain";
include "record.cfm";
out = getTempDirectory() & "expressions-" & createUUID();
cov.report(out, true);
writeOutput(fileRead(out & "/offsets.json"));
</cfscript>
