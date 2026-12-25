component {
    this.name = "lucee-coverage-branches";
    // ?nsc=1 runs a request with full null support, where a struct key can hold null (see run.sh).
    this.nullSupport = (url.nsc ?: "") == "1";
    this.mappings["/luceecoverage"] = getDirectoryFromPath(getCurrentTemplatePath()) & "../../cfml";
    // a folder of its own for the source that stale.cfm edits after recording it (a read-only mount cannot)
    this.staleRoot = getTempDirectory() & "branches-stale";
    directoryCreate(this.staleRoot & "/src", true, true);
    this.mappings["/stale"] = this.staleRoot & "/src";
    this.mappings["/fixture"] = getDirectoryFromPath(getCurrentTemplatePath()) & "src";
}
