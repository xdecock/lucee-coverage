<cfscript>
// The branches of the statements of the fixtures (test/branches/src and statements/src), as the API of Coverage.cfc answers them (capabilities,
// lines, branches, getBranchesNotMeasured), on any engine from Lucee 5.3 on: the agent runs without "expressions" and the listing must be the same
// on every engine, whether the statements are parsed by astFromPath (7.0.0.296+) or by the engine's compiler (before). See statements.sh.
header name="Content-Type" value="text/plain; charset=utf-8";
function canonical(path) {
    return createObject("java", "java.io.File").init(path).getCanonicalPath().replace("\", "/") & "/";
}
here = getDirectoryFromPath(getCurrentTemplatePath());
roots = [
    {"root": canonical(here & ".."), "mapping": "/fixture"},
    {"root": canonical(here), "mapping": "/extra"}
];
for (r in roots) r.cov = new luceecoverage.Coverage(root = r.root, mapping = r.mapping, source = "src");
caps = roots[1].cov.capabilities();
if (caps.recorder == "blocked") {
    // the agent cannot run on this engine (Lucee 7.0.0.395 to 7.0.2.97): begin() must say so, with its own error type, and capabilities() too
    try { roots[1].cov.begin(); writeOutput("begin: no error" & chr(10)); } catch (any e) { writeOutput("begin: " & e.type & chr(10)); }
    writeOutput(serializeJSON(caps));
    abort;
}
roots[1].cov.begin();
c = new fixture.Calc();  c.sign(5); c.sign(5); c.sign(-3);
m = new fixture.Mix();   m.run("a", 2); m.run("b", 3); m.run("a", 1);
e = new fixture.Edge();  e.run(1); e.run(7);
d = new fixture.DoWhile(); d.count(1); d.count(3); d.maybe(false);
g = new extra.Engine();  g.run(1); g.run(3);
// lines that hold several statements, some of which run and some do not (partialLines())
ol = new extra.OneLine();
ol.closureCalled(2); ol.closureNeverCalled(); ol.ifElse(true); ol.ifWithoutElse(false); ol.tryCatch(false); ol.tryCatch(true); ol.loopBody(0); ol.earlyReturn(true); ol.allRun();
ol.lambdaNeverCalled(); ol.lambdaCalled(); ol.arrowInCall([1, 2]); ol.arrowInCallEmpty([]);
bom = new extra.OneLineBom(); bom.a(true); bom.b();
ol.switchCases(2); ol.oneRan();
try { ol.thrown(); } catch (any ignored) { }
// a loop or a try in a finally (FinallyShapes): compiled with the log on, which failed with a NullPointerException before the agent wrote fresh labels
ff = new extra.FinallyShapes(); ff.forInFinally( [1, 2] ); ff.forInFinally( [] ); ff.whileInFinally( 2 ); ff.doWhileInFinally( 2 ); ff.eachInFinally( [1, 2, 3] ); ff.tryInFinally( "ok" ); ff.tryInFinally( "throw" ); ff.guardedCloseInFinally( true ); ff.guardedCloseInFinally( false );
// the defaults of arguments that are expressions (ArgDefaults*): evaluated by the calls that do not pass the argument, never by a metadata walk or a dump
ad = new extra.ArgDefaults();
ad.literal(); ad.literal( "given" ); ad.expression(); ad.expression(); ad.expression( 1 ); ad.alwaysGiven( 1 ); ad.twoOnOneLine(); ad.twoOnOneLine( 1, 2 ); ad.mixed(); ad.mixed( 1, 2, 3 ); ad.containers();
adc = ad.makeClosure(); adc(); adc(); adc( 5 );
ad.f1(); ad.f1(); ad.f2(); ad.f3( 1 ); ad.f12();
savecontent variable="ignored" { // a tag component writes its whitespace
    adt = new extra.ArgDefaultsTag(); adt.literal(); adt.expression(); adt.expression(); adt.expression( 1 ); adt.multiLine(); adt.multiLine( 1, 2 );
}
ignored = [getMetaData( ad ), getMetaData( ad.expression ), getMetaData( adc ), getMetaData( adt ), getMetaData( adt.expression )]; // evaluates the literals, never an expression
savecontent variable="ignored" { dump( var = ad ); dump( var = ad.expression ); dump( var = adt ); } // a dump evaluates every default (Lucee's UDFUtil): the probes are gated on a real call, so it adds no hit
// the statements outside the functions of a component (the pseudo-constructor): 3 instances of each, with request.pseudoMode 1, 2, 2
for (mode in [1, 2, 2]) {
    request.pseudoMode = mode;
    savecontent variable="ignored" { new extra.PseudoScript(); new extra.PseudoTag(); new extra.PseudoChild(); new extra.PseudoOnly(); } // a tag component writes its whitespace
}
// the statements of a static { } block: once per class, however many instances (3 of each; a child runs its own block and, the base being the same, not its parent's again), the static function as before
for (i in [1, 2, 3]) {
    ps = new extra.PseudoStatic(); ps.run(); extra.PseudoStatic::sf();
}
for (i in [1, 2]) {
    pc = new extra.PseudoStaticChild(); pc.runChild();
}
// the property declarations (PseudoProp*): 2 instances of each, url.x is the dynamic default; the getters are called on the instances that have one
url.x = "dyn";
for (i in [1, 2]) {
    savecontent variable="ignored" { // a tag component writes its whitespace
        new extra.PseudoPropScript(); new extra.PseudoPropTag(); new extra.PseudoPropParent(); new extra.PseudoPropChild(); new extra.PseudoPropTagParent(); new extra.PseudoPropTagChild();
        new extra.PseudoPropGetter().getLabel();   new extra.PseudoPropMixed(); new extra.PseudoPropDynamic();
        a = new extra.PseudoPropAccessors(); a.setLabel("q"); a.getLabel(); a.getSize();
        new extra.PseudoPropImpl(); new extra.PseudoPropConcrete();
    }
}
savecontent variable="ignored" {
    url.flag = true; url.n = 0; include "/extra/oneline.cfm";
    url.n = 1; include "/fixture/tags.cfm";
    url.n = 3; include "/fixture/tags.cfm";
    include "/fixture/edge.cfm";
}
createObject("java", "io.github.xdecock.luceecoverage.Coverage").stop();
if (url.keyExists("capabilities")) {
    // what differs per engine: not part of the common listing (statements.sh checks it)
    writeOutput(serializeJSON(roots[1].cov.capabilities()));
    abort;
}
if (url.keyExists("astprobe")) {
    // the raw answer of the AST probe (q1 .. q15: "true", "false" or "unknown"), which astquirks-expected.txt pins; capabilities().astQuirks has the present words only
    raw = createObject("java", "io.github.xdecock.luceecoverage.BranchAnalysis").astQuirks(getPageContext().getClass());
    answer = {};
    for (n = 1; n <= 15; n++) answer["q" & n] = raw.get("q" & n);
    writeOutput(serializeJSON(answer));
    abort;
}
if (url.keyExists("offsets")) {
    // where the tested expression of each decision is (conditions, offsets.txt-like listing: the same on every engine that has offsets) and the
    // check of the offsets of every span and condition (offsetcheck.cfm); an engine without offsets has none of them, and capabilities().offsets says so
    include "/offsetcheck.cfm";
    total = {"spans": 0, "conditions": 0, "points": 0, "problems": 0};
    for (r in roots) {
        for (path in directoryList(r.root & "src", true, "path", "*.cfc|*.cfm").sort("text")) {
            path = replace(path, "\", "/", "all");
            writeOutput("== " & replace(path, r.root, "") & chr(10));
            decisions = r.cov.branches(path);
            source = offsetSource(path);
            for (d in decisions) {
                if (!structKeyExists(d, "condition")) continue;
                c = d.condition;
                writeOutput(d.kind & " line " & d.line & " condition " & c.from.line & ":" & c.from.column & "-" & c.to.line & ":" & c.to.column & " @" & c.from.offset & "-" & c.to.offset & " [" & replace(replace(mid(source, c.from.offset + 1, c.to.offset - c.from.offset), chr(13), "", "all"), chr(10), "⏎", "all") & "]" & chr(10));
            }
            found = offsetProblems(path, decisions);
            total.spans += found.spans; total.conditions += found.conditions; total.points += found.points; total.problems += arrayLen(found.problems);
            for (problem in found.problems) writeOutput("PROBLEM " & problem & chr(10));
            if (listFirst(getFileFromPath(path), ".") contains "PseudoProp") {
                // the key of every counted statement of a property fixture (fileHits: the offset, 0-based in UTF-16 units) and its hits, with the text that starts there
                fh = r.cov.fileHits(path);
                writeOutput("fileHits instrumented=" & fh.instrumented & chr(10));
                for (k in fh.offsets) writeOutput("  @" & k & " hits=" & fh.offsets[k] & " [" & replace(replace(mid(source, k + 1, 30), chr(13), "", "all"), chr(10), "⏎", "all") & "]" & chr(10));
            }
        }
    }
    writeOutput("TOTAL offsets=" & roots[1].cov.capabilities().offsets & " spans=" & total.spans & " conditions=" & total.conditions & " points=" & total.points & " problems=" & total.problems & chr(10));
    abort;
}
for (r in roots) {
    for (path in directoryList(r.root & "src", true, "path", "*.cfc|*.cfm").sort("text")) {
        path = replace(path, "\", "/", "all");
        writeOutput("== " & replace(path, r.root, "") & chr(10));
        // the lines of the engine's own line coverage differ a little from one engine to the next (a do { line): only the lines of the decisions are listed
        hits = r.cov.lines(path);
        decisions = r.cov.branches(path);
        for (d in decisions) {
            arms = [];
            for (arm in d.arms) arms.append(arm.label & ":" & arm.hits);
            writeOutput(d.kind & " line " & d.line & " reached=" & d.reached & " " & arrayToList(arms, ",") & " covered " & d.covered & "/" & d.total & (structKeyExists(hits, d.line) ? "" : " NOT-A-LINE") & chr(10));
        }
        if (listFirst(getFileFromPath(path), ".") contains "Pseudo" || listFirst(getFileFromPath(path), ".") contains "ArgDefaults") {
            // the lines of the pseudo-constructor files are listed: a statement outside the functions is logged (and counted once per instance)
            parts = [];
            for (k in structKeyArray(hits).sort("numeric")) parts.append(k & "=" & hits[k]);
            writeOutput("lines " & arrayToList(parts, " ") & chr(10));
        }
        for (p in r.cov.partialLines(path)) writeOutput("partial line " & p.line & " " & p.reason & " statements=" & p.statements & " notRun=" & p.notRun & chr(10));
        for (n in r.cov.getBranchesNotMeasured(path)) writeOutput("not measured: line " & n.line & " " & n.reason & chr(10));
    }
}
</cfscript>
