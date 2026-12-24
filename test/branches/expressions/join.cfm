<cfscript>
// Lucee 7.1+: analyses an offsets.json (with jumps) exported by another engine against the sources (url.export, see expressions-engines.sh).
header name="Content-Type" value="text/plain";
data = deserializeJSON(fileRead(url.export));
cov = new luceecoverage.Coverage(root = getDirectoryFromPath(getCurrentTemplatePath()), mapping = "/fixture", source = "src");
files = [];
for (name in structKeyArray(data.files)) {
    entry = {"file": name, "path": data.files[name].path, "offsets": data.files[name].offsets, "lines": {}, "executable": 0, "covered": 0};
    if (structKeyExists(data.files[name], "jumps")) entry["jumps"] = data.files[name].jumps;
    files.append(entry);
}
cov.analyzeBranches(files);
include "listing.cfm";
</cfscript>
