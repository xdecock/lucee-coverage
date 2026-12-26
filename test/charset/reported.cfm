<cfscript>
// The export of the run reported by a server whose template charset is UTF-8 (see run.sh): every file is analysed as it was recorded, so its
// decisions, lines and columns included, are the run's (decisions.txt). Writes the reports of each analysis, and leaves no file behind.
setting showDebugOutput = false;
header name="Content-Type" value="text/plain; charset=utf-8";
include "dump.cfm";
root = getDirectoryFromPath(getCurrentTemplatePath());
function copies() {
    return arrayLen(directoryList(getTempDirectory(), false, "name", "luceecoverage-charset-*"));
}
analyses = ["auto"];
if (new luceecoverage.Coverage(root = root, mapping = "/fixture", source = "src").capabilities().parser == "astFromPath") {
    analyses.append("cfml");
}
for (analysis in analyses) {
    coverage = new luceecoverage.Coverage(root = root, mapping = "/fixture", source = "src", level = "full", analysis = analysis);
    files = coverage.filesFromOffsets(url.out & "/offsets.json");
    unanalysed = coverage.analyzeBranches(files);
    // branches(path) gives every decision spans, empty when it has none
    decided = files.map(function(file) {
        for (var decision in file.branches ?: []) decision.spans = decision.spans ?: [];
        return file.file & " " & canonical(file.branches ?: []);
    }).toList(chr(10)) & chr(10);
    fileWrite(url.out & "/decisions-" & analysis & ".txt", decided, "utf-8");
    coverage.reportFromOffsets(url.out & "/offsets.json", url.out & "/reported-" & analysis, true);
    writeOutput(analysis & ": not analysed " & arrayLen(unanalysed) & ", copies left " & copies() & chr(10));
}
</cfscript>
