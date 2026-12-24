component {
    this.name = "lucee-coverage-statements";
    this.mappings["/luceecoverage"] = getDirectoryFromPath(getCurrentTemplatePath()) & "../../../cfml";
    this.mappings["/fixture"] = getDirectoryFromPath(getCurrentTemplatePath()) & "../src";
    this.mappings["/extra"] = getDirectoryFromPath(getCurrentTemplatePath()) & "src";
}
