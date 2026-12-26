<cfscript>
// Lines of a page whose literal texts Lucee externalizes (externalizeStringGte) must be the ones it reports with the setting off. Prints PASS/FAIL (see run.sh).
header name="Content-Type" value="text/plain";
function note(text) { writeOutput(text & chr(10)); }
function check(ok, what) { note((ok ? "PASS" : "FAIL") & ": " & what); }
function show(lines) {
    var keys = structKeyArray(lines);
    arraySort(keys, "numeric");
    return keys.map(function(k) { return k & ":" & lines[k]; }).toList(" ");
}
function measured(cov, name) {
    for (var f in cov.measure().files) {
        if (listLast(f.path, "/") == name) return show(f.lines);
    }
    return "(not measured)";
}
function expect(what, actual, wanted) {
    check(compare(actual, wanted) == 0, what & ": " & actual & (actual == wanted ? "" : " (expected " & wanted & ")"));
}
function runPage(template) {
    savecontent variable="local.out" { include template=arguments.template; }
    return local.out;
}
note("lucee " & server.lucee.version);
cov = new luceecoverage.Coverage(root=getDirectoryFromPath(getCurrentTemplatePath()), mapping="/fixture", source="src");
cov.begin();
out = runPage("/fixture/page.cfm");
new fixture.Comp().shape(1);
expect("page.cfm", measured(cov, "page.cfm"), "1:1 2:1 3:1 5:0 7:1 8:1 9:1 11:1 12:2 14:1 16:0 18:1 19:2");
expect("Comp.cfc", measured(cov, "Comp.cfc"), "3:1 4:1 8:1 9:1");
// the setting took effect (or not): the engine writes the texts beside the class
note("externalized " & yesNoFormat(arrayLen(directoryList(expandPath("{lucee-web}/cfclasses"), true, "path", "page_cfm$cf.txt"))));

// a file written again while the server runs: the second class reads the second .txt
gen = new luceecoverage.Coverage(root="/tmp/externalize/", mapping="/gen", source="src");
gen.begin();
nl = chr(10);
for (i = 1; i <= 3; i++) {
    fileWrite("/tmp/externalize/src/v.cfm", repeatString("<cfset x = 1>" & nl, i) & "<cfif x eq 2>" & nl & repeatString(" ", 30) & nl & "<p>skipped text number #i#, long enough</p>" & nl & "</cfif>" & nl, "utf-8");
    sleep(1100);
    pagePoolClear(); // Lucee 5.3 does not look at the file again within one request without it
    gen.begin();
    runPage("/gen/v.cfm");
    expect("v.cfm written " & i & " times", measured(gen, "v.cfm"), ["1:1 2:1 4:0", "1:1 2:1 3:1 5:0", "1:1 2:1 3:1 4:1 6:0"][i]);
}
</cfscript>
