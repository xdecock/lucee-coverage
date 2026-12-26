<cfscript>
// A value as one line, keys in order: what two analyses of the same files must write alike (decisions with their lines, hits, spans and columns).
function canonical(value) {
    if (isArray(arguments.value)) {
        return "[" & arguments.value.map(function(item) { return canonical(item); }).toList(",") & "]";
    }
    if (isStruct(arguments.value)) {
        var keys = structKeyArray(arguments.value).map(function(key) { return lCase(key); });
        keys.sort("text");
        var text = [];
        for (var key in keys) {
            text.append(key & ":" & canonical(arguments.value[key]));
        }
        return "{" & text.toList(",") & "}";
    }
    return toString(arguments.value);
}
</cfscript>
<cfscript>
// decisions.txt: the run's decisions of each file of its export, one line a file (what reported.cfm compares with).
function writeDecisions(coverage, out) {
    var data = deserializeJSON(fileRead(arguments.out & "/offsets.json", "utf-8"));
    var decided = structKeyArray(data.files).sort("text").map(function(name) {
        return name & " " & canonical(coverage.branches(data.files[name].path));
    });
    fileWrite(arguments.out & "/decisions.txt", decided.toList(chr(10)) & chr(10), "utf-8");
}
</cfscript>
