component {
    this.name = "lucee-coverage-fixtures";
    // The components under test come from the unzipped release, not from the checkout.
    cfml = server.system.environment.LUCEE_COVERAGE_HOME & "/cfml";
    this.mappings["/luceecoverage"] = cfml;
    this.mappings["/fixture"] = getDirectoryFromPath(getCurrentTemplatePath()) & "src";
    // Code that is not under test: the agent can be told not to instrument it (see test/check.sh).
    this.mappings["/vendor"] = getDirectoryFromPath(getCurrentTemplatePath()) & "vendor";
}
