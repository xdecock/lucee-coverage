component {
    this.name = "lucee-coverage-recorder";
    // A file rewritten between two runs must be compiled again.
    this.inspectTemplate = "always";
    this.mappings["/luceecoverage"] = getDirectoryFromPath(getCurrentTemplatePath()) & "../../cfml";
    this.mappings["/fixture"] = getDirectoryFromPath(getCurrentTemplatePath()) & "src";
    // Written by run.cfm: one file per tag snippet of tags.json.
    this.mappings["/tagsgen"] = "/tmp/recorder-tags/src";
    // Written by run.cfm: the variants of a file, as a mutation run would produce them.
    this.mappings["/gen"] = "/tmp/recorder-root/src";
}
