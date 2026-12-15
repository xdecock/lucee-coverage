component {
    this.name = "lucee-coverage-branches";
    // ?nsc=1 runs a request with full null support, where a struct key can hold null (see run.sh).
    this.nullSupport = (url.nsc ?: "") == "1";
    this.mappings["/luceecoverage"] = getDirectoryFromPath(getCurrentTemplatePath()) & "../../cfml";
    this.mappings["/fixture"] = getDirectoryFromPath(getCurrentTemplatePath()) & "src";
}
