<cfscript>
// Runs the fixtures with known arguments and lists the branches inside expressions that the agent's jump counts give.
header name="Content-Type" value="text/plain";
if (url.keyExists("limits")) {
    // what the engine cannot do (capabilities().limits): expressions.sh picks the expected listing with it
    writeOutput(serializeJSON(new luceecoverage.Coverage(root = getDirectoryFromPath(getCurrentTemplatePath()), mapping = "/fixture", source = "src").capabilities().limits));
    abort;
}
include "record.cfm";
measured = cov.measure();
cov.analyzeBranches(measured.files);
files = measured.files;
include "listing.cfm";
</cfscript>
