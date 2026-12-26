component {
    this.name = "lucee-coverage-equivalence";
    this.nullSupport = (url.nsc ?: "") == "1" || (url.corpus ?: "") == "expressions";
    this.mappings["/luceecoverage"] = "/cfml";
    this.mappings["/fixture"] = (url.corpus ?: "") == "expressions" ? "/fx/expressions/src" : "/fx/branches/src";
    this.mappings["/fexpr"] = "/fx/expressions";
    this.mappings["/tbsys"] = (url.corpus ?: "") == "edge" ? "/fx/edge/system" : "/fx/tb/system";
    this.mappings["/cr_lf"] = getTempDirectory() & "lucee-coverage-cr/lf/system";
    this.mappings["/cr_cr"] = getTempDirectory() & "lucee-coverage-cr/cr/system";
}
