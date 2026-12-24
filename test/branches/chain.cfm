<cfscript>
// The limit on a condition chain (docs/usage.md: expression-too-long): an expression with 200 nested logical operators is measured, one with 201
// is left out and listed, and so is a far longer one; the statements around it are measured as usual, nothing crashes, and the Java and the CFML
// analysis give the same. The source is written here (the chains are generated). Prints PASS/FAIL lines (see chain.sh).
header name="Content-Type" value="text/plain";
setting requesttimeout = 600;
function check(ok, what) { writeOutput((ok ? "PASS" : "FAIL") & ": " & what & chr(10)); }
function canon(v) {
    if (isArray(v)) return "[" & arrayToList(v.map(function(x) { return canon(x); }), ",") & "]";
    if (isStruct(v)) {
        var keys = structKeyArray(v);
        keys.sort("textnocase");
        return "{" & arrayToList(keys.map(function(k) { return lcase(k) & ":" & (isNull(v[k]) ? "null" : canon(v[k])); }), ",") & "}";
    }
    return isNumeric(v) ? toString(val(v)) : toString(v);
}
// an expression with this many operators, all of one shape
function chain(shape, operators) {
    var text = createObject("java", "java.lang.StringBuilder").init();
    for (var i = 1; i <= operators; i++) text.append(shape == "and" ? "a && " : (shape == "paren" ? "a && ( " : (shape == "ternary" ? "a ? 1 : " : "a ?: ")));
    text.append("a");
    if (shape == "paren") text.append(repeatString(" )", operators));
    return text.toString();
}

// One component for each case: Lucee compiles the functions of a component into one method, and a method that is too large with the agent's
// counters is not instrumented. In each, a statement after the chain, in the same method, is its neighbour.
cases = []; // {name, shape, operators}
for (shape in ["and", "paren", "ternary", "elvis"]) {
    cases.append({"name": shape & "AtLimit", "shape": shape, "operators": 200});
    cases.append({"name": shape & "Over", "shape": shape, "operators": 201});
}
cases.append({"name": "huge", "shape": "and", "operators": 999});

root = getTempDirectory() & "branches-stale"; // the folder of the /stale mapping (Application.cfc)
for (c in cases) {
    c["file"] = root & "/src/Chain_" & c.name & ".cfc";
    source = ["component {", "    function f( a ) {"];
    if (c.name == "huge") {
        source.append("        if ( " & chain(c.shape, c.operators) & " ) {");
        source.append("            var x = a && a;");
        source.append("        }");
    } else {
        source.append("        var y = " & chain(c.shape, c.operators) & ";");
        source.append("        var x = a && a;");
    }
    source.append("        var z = a || a;");
    source.append("    }");
    source.append("}");
    c["neighbours"] = c.name == "huge" ? [4, 6] : [4, 5];
    fileWrite(c.file, arrayToList(source, chr(10)));
}

probe = new luceecoverage.Coverage(root = root, mapping = "/stale", source = "src");
caps = probe.capabilities();
analyses = ["java"];
if (caps.parser == "astFromPath") analyses.append("cfml");
else writeOutput("SKIP: the CFML analysis (parser " & caps.parser & ")" & chr(10));
if (!caps.expressions) writeOutput("SKIP: the decisions inside expressions (" & caps.expressionsReason & ")" & chr(10));
// An astFromPath tree that says ternary-spans (LDEV-5977, Lucee 7.0.x) gives a ternary its consequent as its alternate too: a ternary nested in the
// else result is not in the tree, so no chain of ternaries can be matched with the jumps, short or long, and its statement is left out.
noAlternate = arrayFind(caps.limits, "ternary-spans") > 0;
covs = {};
for (a in analyses) covs[a] = new luceecoverage.Coverage(root = root, mapping = "/stale", source = "src", analysis = a);
covs["java"].begin();
for (c in cases) createObject("component", "stale.Chain_" & c.name).f(true);
createObject("java", "io.github.xdecock.luceecoverage.Coverage").stop();

// A closure inside an expression over the limit: the expression is left out, the statements of the closure keep their decisions.
closureFile = root & "/src/Chain_closure.cfc";
fileWrite(closureFile, arrayToList(["component {", "    function f( a ) {", "        var y = " & repeatString("a && ", 201) & "arrayFilter( [ 1 ], function( v ) {",
    "            if ( v ) { return true; }", "            return false;", "        } ).len();", "    }", "}"], chr(10)));
for (a in analyses) {
    covs[a].begin();
    createObject("component", "stale.Chain_closure").f(true);
    createObject("java", "io.github.xdecock.luceecoverage.Coverage").stop();
    var kept = 0;
    for (d in covs[a].branches(closureFile)) if (d.kind == "if") kept++;
    check(kept == 1, a & ": closure: the if of a closure inside an expression over the limit is kept (" & kept & ")");
}
covs["java"].begin();
for (c in cases) createObject("component", "stale.Chain_" & c.name).f(true);
createObject("java", "io.github.xdecock.luceecoverage.Coverage").stop();

results = {};
for (a in analyses) {
    cov = covs[a];
    results[a] = "";
    for (c in cases) {
        lines = cov.lines(c.file);
        decisions = cov.branches(c.file);
        listed = [];
        for (n in cov.getBranchesNotMeasured(c.file)) listed.append(n.line & " " & n.reason);
        results[a] &= canon(decisions) & serializeJSON(listed);
        inside = {}; // line -> decisions inside expressions
        ifs = 0;
        for (d in decisions) {
            if (listFind("and,or,ternary,elvis", d.kind)) inside[d.line] = (inside[d.line] ?: 0) + 1;
            if (d.kind == "if") ifs++;
        }
        label = a & ": " & c.name & ": ";
        check(structKeyExists(lines, 3) && lines[3] > 0 && structKeyExists(lines, c.neighbours[2]), label & "the lines are measured");
        if (c.name == "huge") check(ifs == 1, label & "the if keeps its own decision (" & ifs & ")");
        over = c.operators > 200;
        lost = noAlternate && c.shape == "ternary";
        each = c.shape == "and" || c.shape == "paren" ? 2 : 1; // an operator: two operands, or one decision
        if (caps.expressions) {
            want = lost ? ["3 jump-count-mismatch"] : (over ? ["3 expression-too-long"] : []);
            check(serializeJSON(listed) == serializeJSON(want), label & "not measured " & serializeJSON(listed) & ", expected " & serializeJSON(want));
            expected = over || lost ? 0 : each * c.operators;
            check((inside[3] ?: 0) == expected, label & "the chain has " & expected & " decisions (" & (inside[3] ?: 0) & ")");
            check((inside[c.neighbours[1]] ?: 0) == 2 && (inside[c.neighbours[2]] ?: 0) == 2, label & "the statements next to it are measured");
        } else {
            check(arrayLen(listed) == 0, label & "nothing is listed as not measured: " & serializeJSON(listed));
        }
    }
}
if (arrayLen(analyses) == 2) check(results.java == results.cfml, "the Java and the CFML analysis give the same decisions and the same not-measured lines");
</cfscript>
