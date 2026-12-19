<cfscript>
// Runs the fixtures with known arguments and lists the branches inside expressions that the agent's jump counts give.
header name="Content-Type" value="text/plain";
include "record.cfm";
measured = cov.measure();
cov.analyzeBranches(measured.files);
files = measured.files;
include "listing.cfm";
</cfscript>
