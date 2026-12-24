component {
    this.name = "lucee-coverage-per-request";
    this.inspectTemplate = "always";
    this.mappings["/luceecoverage"] = getDirectoryFromPath(getCurrentTemplatePath()) & "../../cfml";
    this.mappings["/app"] = getDirectoryFromPath(getCurrentTemplatePath()) & "src";
}
