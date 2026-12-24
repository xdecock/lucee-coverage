<cfscript>
// The argument defaults with the agent started with defaults=all (defaults.sh): the literal ones are probed too, through the gate on a real call.
// ?scenario=real: calls that need defaults and calls that do not, then the metadata and the dumps; ?scenario=walk: only the metadata and the dumps (nothing is called).
// Lists the lines of the two ArgDefaults fixtures with their hits, and the quirk word the execution probe decides.
header name="Content-Type" value="text/plain; charset=utf-8";
function canonical(path) {
    return createObject("java", "java.io.File").init(path).getCanonicalPath().replace("\", "/") & "/";
}
here = getDirectoryFromPath(getCurrentTemplatePath());
root = canonical(here);
cov = new luceecoverage.Coverage(root = root, mapping = "/extra", source = "src");
caps = cov.capabilities();
if (caps.recorder == "blocked") { writeOutput("recorder blocked"); abort; }
cov.begin();
ad = new extra.ArgDefaults();
savecontent variable="ignored" { adt = new extra.ArgDefaultsTag(); }
if (url.scenario == "real") {
    ad.literal(); ad.literal( "given" ); ad.expression(); ad.expression(); ad.expression( 1 ); ad.alwaysGiven( 1 ); ad.twoOnOneLine(); ad.twoOnOneLine( 1, 2 ); ad.mixed(); ad.mixed( 1, 2, 3 ); ad.containers();
    adc = ad.makeClosure(); adc(); adc(); adc( 5 );
    ad.f1(); ad.f1(); ad.f2(); ad.f3( 1 ); ad.f12();
    savecontent variable="ignored" { adt.literal(); adt.expression(); adt.expression(); adt.expression( 1 ); adt.multiLine(); adt.multiLine( 1, 2 ); }
}
// the metadata walk of a framework, and the dumps: they evaluate defaults and are not executions
ignored = [getMetaData( ad ), getMetaData( ad.expression ), getMetaData( adt ), getMetaData( adt.expression )];
savecontent variable="ignored" { dump( var = ad ); dump( var = ad.expression ); dump( var = adt ); dump( var = adt.expression ); }
createObject("java", "io.github.xdecock.luceecoverage.Coverage").stop();
writeOutput("quirk default-arguments-unlogged " & (caps.quirks.contains("default-arguments-unlogged") ? "present" : "absent") & chr(10));
for (name in ["ArgDefaults.cfc", "ArgDefaultsTag.cfc"]) {
    hits = cov.lines(root & "src/" & name);
    parts = [];
    for (k in structKeyArray(hits).sort("numeric")) parts.append(k & "=" & hits[k]);
    writeOutput(name & " lines " & arrayToList(parts, " ") & chr(10));
}
</cfscript>
