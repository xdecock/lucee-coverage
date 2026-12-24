component {
    this.name = "lucee-coverage-engines-70x";
    this.mappings["/luceecoverage"] = getDirectoryFromPath(getCurrentTemplatePath()) & "../../../cfml";
    this.mappings["/fixture"] = getDirectoryFromPath(getCurrentTemplatePath()) & "../src";
}
