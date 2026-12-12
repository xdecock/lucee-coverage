component {
    this.name = "lucee-coverage-fixtures";
    // The components under test come from the unzipped release, not from the checkout.
    cfml = server.system.environment.LUCEE_COVERAGE_HOME & "/cfml";
    this.mappings["/luceecoverage"] = cfml;
    this.mappings["/fixture"] = getDirectoryFromPath(getCurrentTemplatePath()) & "src";
}
