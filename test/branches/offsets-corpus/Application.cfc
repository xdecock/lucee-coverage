component {
    this.name = "lucee-coverage-offsets-corpus";
    this.mappings["/luceecoverage"] = getDirectoryFromPath(getCurrentTemplatePath()) & "../../../cfml";
    this.mappings["/checks"] = "/checks"; // test/branches, shared with the other suites (offsetcheck.cfm)
    // the folder of sources to load, given by offsets-corpus.sh: /corpus/<i>/<source>, called by its own mapping
    this.mappings["/corpusmap"] = "/corpus/" & val(url.i ?: 0) & "/" & (url.src ?: "src");
}
