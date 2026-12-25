component {
    this.name = "lucee-coverage-execprobe";
    this.inspectTemplate = "always";
    this.mappings["/luceecoverage"] = getDirectoryFromPath(getCurrentTemplatePath()) & "../../cfml";
}
