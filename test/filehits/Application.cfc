component {
    this.name = "lucee-coverage-filehits";
    this.inspectTemplate = "always";
    this.mappings["/luceecoverage"] = getDirectoryFromPath(getCurrentTemplatePath()) & "../../cfml";
    // One folder reachable through two application mappings and through the webroot (/src/...): Lucee compiles a page once per mapping that reaches it.
    this.mappings["/viaA"] = getDirectoryFromPath(getCurrentTemplatePath()) & "src";
    this.mappings["/viaB"] = getDirectoryFromPath(getCurrentTemplatePath()) & "src";
    // Written by run.cfm (a tmpfs under the webroot). "never": the engine's own freshness check never looks at the file again after the first load,
    // so only recompile() can make it read the new source.
    this.mappings["/genN"] = {physical: getDirectoryFromPath(getCurrentTemplatePath()) & "gen", inspect: "never"};
}
