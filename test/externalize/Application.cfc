component {
    this.name = "lucee-coverage-externalize";
    this.inspectTemplate = "always";
    this.mappings["/luceecoverage"] = getDirectoryFromPath(getCurrentTemplatePath()) & "../../cfml";
    this.mappings["/fixture"] = getDirectoryFromPath(getCurrentTemplatePath()) & "src";
    directoryCreate("/tmp/externalize/src", true, true);
    this.mappings["/gen"] = "/tmp/externalize/src";
}
