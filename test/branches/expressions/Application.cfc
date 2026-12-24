component {
    this.name = "expressions";
    this.nullSupport = true; // the fixtures use the null literal
    this.mappings["/luceecoverage"] = "/cfml";
    // a folder of its own for the source that api.cfm edits after recording it (a read-only mount cannot)
    this.staleRoot = getTempDirectory() & "expressions-stale";
    directoryCreate(this.staleRoot & "/src", true, true);
    this.mappings["/stale"] = this.staleRoot & "/src";
    this.mappings["/fixture"] = getDirectoryFromPath(getCurrentTemplatePath()) & "src";
}
