<cfscript>
// One request: record, run a page and a component method, write the reports.
coverage = new luceecoverage.Coverage(root = expandPath("/"), mapping = "/fixture", source = "src");
coverage.begin();
include "/fixture/page.cfm";
new fixture.Calc().sign(5);
new fixture.TagCalc().sign(5);
// A closure defined in one component and called from another: its statements belong to the defining file.
new fixture.Caller().apply(new fixture.Closures().make());
// A component outside src: it runs while recording and is compiled with or without the log calls, depending on the agent's include folders.
new vendor.Lib().twice(2);
result = coverage.report(url.outputDir, true);
vendor = new luceecoverage.Coverage(root = expandPath("/"), mapping = "/vendor", source = "vendor").measure();
result.vendorExecutable = arrayLen(vendor.files) ? vendor.files[1].executable : -1;
writeOutput(serializeJSON(result));
</cfscript>
