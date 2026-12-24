<cfscript>
// The check of the offsets of the answers of branches(): for every span and every condition of the decisions of a file, the text sliced from
// the source by the offsets must be the text under the line:column range, and offset, line and column must agree (UTF-16 units: an astral
// character counts 2, a tab 1, a carriage return before a line feed is the last character of its line, a byte order mark is not counted).
// offsetProblems( path, decisions ) returns {points, ranges, spans, conditions, problems: [string]}.
function offsetSource(path) {
    var source = charsetEncode(fileReadBinary(path), "utf-8");
    return len(source) && asc(left(source, 1)) == 65279 ? mid(source, 2, len(source)) : source;
}
// the text of a range found by its lines and columns only: the lines are cut at each line feed (a carriage return stays in its line)
function textByColumns(lines, from, to) {
    var text = "";
    for (var l = from.line; l <= to.line; l++) {
        var line = lines[l];
        var a = l == from.line ? from.column : 1;
        var b = l == to.line ? to.column - 1 : len(line) + 1; // up to and with the line feed
        text &= (l > from.line ? chr(10) : "") & mid(line, a, max(b - a + 1, 0));
    }
    return text;
}
function offsetProblems(path, decisions) {
    var source = offsetSource(path);
    var lines = source.split(chr(10), -1);
    var starts = [];
    var at = 0;
    for (var line in lines) { starts.append(at); at += len(line) + 1; }
    var found = {"points": 0, "ranges": 0, "spans": 0, "conditions": 0, "problems": []};
    var ranges = [];
    for (var d in decisions) {
        for (var s in d.spans ?: []) ranges.append({"what": "span", "d": d, "r": s});
        if (structKeyExists(d, "condition")) ranges.append({"what": "condition", "d": d, "r": d.condition});
    }
    for (var item in ranges) {
        var r = item.r;
        var label = "line " & item.d.line & " " & item.d.kind & " " & item.what;
        found.ranges++;
        found[item.what == "span" ? "spans" : "conditions"]++;
        var ok = true;
        for (var end in ["from", "to"]) {
            if (!structKeyExists(r, end) || !structKeyExists(r[end], "line") || !structKeyExists(r[end], "column") || !structKeyExists(r[end], "offset")) {
                found.problems.append(label & ": " & end & " has no line, column and offset");
                ok = false;
                continue;
            }
            var p = r[end];
            found.points++;
            if (p.line < 1 || p.line > arrayLen(lines) || p.column < 1 || p.offset < 0 || p.offset > len(source)) {
                found.problems.append(label & ": " & end & " is outside the file (" & p.line & ":" & p.column & " @" & p.offset & ")");
                ok = false;
            } else if (starts[p.line] + p.column - 1 != p.offset) {
                found.problems.append(label & ": " & end & " " & p.line & ":" & p.column & " is not offset " & p.offset);
                ok = false;
            }
        }
        if (!ok) continue;
        if (r.to.offset <= r.from.offset) {
            found.problems.append(label & ": empty or backward range @" & r.from.offset & "-" & r.to.offset);
            continue;
        }
        var sliced = mid(source, r.from.offset + 1, r.to.offset - r.from.offset);
        var byColumns = textByColumns(lines, r.from, r.to);
        if (sliced != byColumns) found.problems.append(label & ": the offsets give [" & sliced & "], the lines and columns [" & byColumns & "]");
        if (trim(sliced) != sliced || sliced == "") found.problems.append(label & ": blank at an end");
        if (item.what == "span" && structKeyExists(item.d, "condition") && structKeyExists(item.d.condition, "from")
            && (r.from.offset < item.d.condition.from.offset || r.to.offset > item.d.condition.to.offset)) {
            found.problems.append(label & ": not inside the condition of its decision");
        }
    }
    return found;
}
</cfscript>