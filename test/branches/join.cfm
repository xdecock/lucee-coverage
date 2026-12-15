<cfscript>
// Lucee 7.1+: analyses an offsets.json exported by another engine against the sources (url.export, see engines.sh).
header name="Content-Type" value="text/plain";
data = deserializeJSON(fileRead(url.export));
files = [];
for (name in structKeyArray(data.files)) {
    files.append({"file": name, "path": data.files[name].path, "offsets": data.files[name].offsets});
}
include "listing.cfm";
</cfscript>
