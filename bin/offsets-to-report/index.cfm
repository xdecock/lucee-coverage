<cfscript>
// Writes cobertura.xml, summary.txt and index.html from an offsets.json (see offsets-to-report.sh).
header name="Content-Type" value="text/plain";
try {
    coverage = new luceecoverage.Coverage(root = url.root, mapping = "/none", source = "src");
    result = coverage.reportFromOffsets("/in/offsets.json", "/out", (url.branches ?: "1") == "1");
    writeOutput("ok " & serializeJSON(result));
} catch (any e) {
    writeOutput("ERROR: " & e.message & (len(e.detail) ? " " & e.detail : ""));
}
</cfscript>
