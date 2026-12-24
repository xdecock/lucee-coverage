component {
    this.name = "lucee-coverage-multimapping";
    this.inspectTemplate = "always";
    this.mappings["/luceecoverage"] = getDirectoryFromPath(getCurrentTemplatePath()) & "../../cfml";
    // One folder, reachable through the application's mapping /viaA and through the webroot (the mapping "/"): /src/... Lucee compiles a page once per
    // mapping that reaches it. /viaB points at the same folder as /viaA: two application mappings of one folder share their pages.
    this.mappings["/viaA"] = getDirectoryFromPath(getCurrentTemplatePath()) & "src";
    this.mappings["/viaB"] = getDirectoryFromPath(getCurrentTemplatePath()) & "src";
    // A folder written by run.cfm (a tmpfs under the webroot): a file that is edited between the two mappings that load it.
    this.mappings["/genA"] = getDirectoryFromPath(getCurrentTemplatePath()) & "gen";
}
