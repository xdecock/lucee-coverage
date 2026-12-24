<cfscript>
// Writes cobertura.xml, summary.txt and index.html from an offsets.json (see offsets-to-report.sh). The root is the folder the caller of the script
// gave (never the "root" of the export): only sources under it are read. Takes nothing from the request.
// Answers "ok skipped=N outside=N files=N", then lines to print; or "ERROR: ...".
header name="Content-Type" value="text/plain; charset=utf-8";
try {
    root = server.system.environment.COVERAGE_ROOT;
    coverage = new luceecoverage.Coverage(root = root, mapping = "/none", source = "src");
    result = coverage.reportFromOffsets("/in/offsets.json", "/out", server.system.environment.COVERAGE_BRANCHES == "1");
    outside = 0;
    for (s in result.skipped) if (findNoCase("outside the root", s.reason)) outside++;
    writeOutput("ok skipped=" & arrayLen(result.skipped) & " outside=" & outside & " files=" & result.files & chr(10));
    exported = deserializeJSON(fileRead("/in/offsets.json", "utf-8"));
    if (structKeyExists(exported, "root") && compare(exported.root, root) != 0) {
        writeOutput("note: the root of the export is " & exported.root & ": the paths of the report are relative to it (--root)" & chr(10));
    }
    writeOutput(fileRead("/out/summary.txt", "utf-8"));
} catch (any e) {
    writeOutput("ERROR: " & e.message & (len(e.detail) ? " " & e.detail : ""));
}
</cfscript>
