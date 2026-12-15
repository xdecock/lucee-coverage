<cfscript>
// One request: record, run a page and a component method, write the reports.
coverage = new luceecoverage.Coverage(root = expandPath("/"), mapping = "/fixture", source = "src");
coverage.begin();
include "/fixture/page.cfm";
new fixture.Calc().sign(5);
new fixture.TagCalc().sign(5);
// A closure defined in one component and called from another: its statements belong to the defining file.
new fixture.Caller().apply(new fixture.Closures().make());
writeOutput(serializeJSON(coverage.report(url.outputDir, true)));
</cfscript>
