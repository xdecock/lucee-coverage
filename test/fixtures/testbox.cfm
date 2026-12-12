<cfscript>
// TestBox writes its files but does not create their folder.
directoryCreate(url.outputDir, true, true);
// TestBox with the coverage generator: the specs run Calc.cfc, TestBox writes its SonarQube file and code browser.
testbox = new testbox.system.TestBox(
    bundles = "specs.CalcTest",
    options = {
        coverage: {
            enabled: true,
            generator: "luceecoverage.TestBoxCoverageGenerator",
            pathToCapture: expandPath("/"),
            mapping: "/fixture",
            source: "src",
            whitelist: "src/",
            sonarQube: {XMLOutputPath: url.outputDir & "/sonarqube.xml"},
            browser: {outputDir: url.outputDir & "/browser"}
        }
    }
);
writeOutput(testbox.run(reporter = "text"));
if (!testbox.getResult().getCoverageEnabled()) {
    cfheader(statusCode = 500);
    writeOutput("TestBox did not enable coverage");
}
</cfscript>
