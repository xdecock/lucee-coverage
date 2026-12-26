component {
    this.name = "lucee-coverage-closingtext";
    this.mappings["/luceecoverage"] = getDirectoryFromPath(getCurrentTemplatePath()) & "../../cfml";
    this.mappings["/fixture"] = getDirectoryFromPath(getCurrentTemplatePath()) & "src";
}
