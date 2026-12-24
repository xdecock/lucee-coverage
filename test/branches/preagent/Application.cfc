component {
    this.name = "lucee-coverage-preagent";
    this.mappings["/luceecoverage"] = getDirectoryFromPath(getCurrentTemplatePath()) & "../../../cfml";
    this.mappings["/pre"] = getDirectoryFromPath(getCurrentTemplatePath()) & "src";
}
