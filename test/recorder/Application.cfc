component {
    this.name = "lucee-coverage-recorder";
    // A file rewritten between two runs must be compiled again.
    this.inspectTemplate = "always";
    this.mappings["/luceecoverage"] = getDirectoryFromPath(getCurrentTemplatePath()) & "../../cfml";
    this.mappings["/fixture"] = getDirectoryFromPath(getCurrentTemplatePath()) & "src";
    // The folders of the two mappings below exist before the mappings are read: Lucee 5.3 does not find a component through a mapping whose folder was made later, in the request that did it.
    directoryCreate("/tmp/recorder-tags/src", true, true);
    directoryCreate("/tmp/recorder-root/src", true, true);
    // Written by run.cfm: one file per tag snippet of tags.json.
    this.mappings["/tagsgen"] = "/tmp/recorder-tags/src";
    // Written by run.cfm: the variants of a file, as a mutation run would produce them.
    this.mappings["/gen"] = "/tmp/recorder-root/src";
}
