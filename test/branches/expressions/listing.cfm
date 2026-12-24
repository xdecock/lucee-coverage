<cfscript>
// Lists, for the files of "files" analysed by analyzeBranches, the decisions inside expressions (see run.cfm), and under each the
// spans it carries: where it is (line:column, 1-based, the end exclusive), how often it was evaluated, and the text of the source under it.
// A span is checked on the way: inside the file, not overlapping another span of its decision, and the text is a complete expression
// (balanced brackets and quotes, no operator, blank or comment at an end: Spans.conformance(); a comment inside is fine), whatever the engine:
// a span that ends or starts with a comment (Lucee 8.0 ends a node after the comment of its line) is reported there.
kinds = "ternary,and,or,elvis";
checker = new luceecoverage.Spans("");
// the text of a source as the parser reads it: a byte order mark is not in it
function sourceLines(path) {
    var source = charsetEncode(fileReadBinary(path), "utf-8");
    if (len(source) && asc(left(source, 1)) == 65279) source = mid(source, 2, len(source));
    var lines = [];
    for (var line in source.split(chr(10), -1)) lines.append(replace(line, chr(13), "", "all"));
    return lines;
}
function textUnder(lines, span) {
    var text = "";
    for (var l = span.from.line; l <= span.to.line; l++) {
        if (l > arrayLen(lines)) return "";
        var from = l == span.from.line ? span.from.column : 1;
        var to = l == span.to.line ? span.to.column - 1 : len(lines[l]);
        text &= (l > span.from.line ? "⏎" : "") & mid(lines[l], from, max(to - from + 1, 0));
    }
    return text;
}
function startsBefore(a, b) { return a.line < b.line || (a.line == b.line && a.column < b.column); }
// the files in the order of the file system, which is not the same everywhere
files.sort(function(a, b) { return compare(a.file, b.file); });
for (file in files) {
    writeOutput("== " & file.file & chr(10));
    lines = sourceLines(file.path);
    spanCount = 0;
    broken = [];
    for (decision in file.branches ?: []) {
        if (!listFind(kinds, decision.kind)) continue;
        parts = [];
        for (arm in decision.arms) parts.append(arm.label & "=" & arm.hits);
        writeOutput(decision.kind & " line " & decision.line & " reached=" & decision.reached & " " & arrayToList(parts, " ") & chr(10));
        for (i = 1; i <= arrayLen(decision.spans ?: []); i++) {
            span = decision.spans[i];
            spanCount++;
            text = textUnder(lines, span);
            writeOutput("  span " & span.from.line & ":" & span.from.column & "-" & span.to.line & ":" & span.to.column & " hits=" & span.hits & " [" & text & "]" & chr(10));
            reason = checker.conformance(replace(text, "⏎", chr(10), "all"));
            if (span.hits < 0) reason = "negative hits";
            if (span.to.line > arrayLen(lines) || span.from.line < 1 || !startsBefore(span.from, span.to)) reason = "outside the file";
            if (i > 1 && startsBefore(span.from, decision.spans[i - 1].to)) reason = "overlaps the span before";
            if (reason != "") broken.append("line " & decision.line & " " & decision.kind & ": " & reason);
        }
    }
    if (structKeyExists(file, "expressionLinesNotMeasured")) writeOutput("statements not measured: " & file.expressionLinesNotMeasured & chr(10));
    for (u in file.expressionUnmeasured ?: []) writeOutput("  line " & u.line & ": " & u.expected & " jumps expected, " & u.actual & " found" & (structKeyExists(u, "reason") ? " (" & u.reason & ")" : "") & chr(10));
    writeOutput("spans: " & spanCount & ", " & (arrayLen(broken) ? arrayLen(broken) & " not a complete expression: " & arrayToList(broken, "; ") : "every one a complete expression") & chr(10));
}
</cfscript>
<cfscript>
// the check itself: what it refuses, and what it lets through
writeOutput("== conformance" & chr(10));
for (sample in ["a", "!a", "a.b(1, ')')", "[1, {k: 2}]", "a &&", "a ?", "(a", "a)", "a ]", "'x", " a", "a ", "", "and a", "a eq", "a.", "x##y##z", "x##y", "a // c", "/* c */ a", "a /* c */", "a <!--- c --->", "// c", "a && // it's (" & chr(10) & " b", "f(a /* ) */, 'x // y')"]) {
    writeOutput("[" & sample & "] " & (checker.conformance(sample) == "" ? "ok" : checker.conformance(sample)) & chr(10));
}
</cfscript>
