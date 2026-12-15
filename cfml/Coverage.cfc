/**
 * Line coverage of a folder of CFML templates, from the io.github.xdecock.luceecoverage bundle (see docs/how-it-works.md).
 *
 * begin() starts recording; report() writes cobertura.xml (GitLab), summary.txt and index.html (and offsets.json on request).
 * measure() and write() are the same in two steps, for callers that want the data (see TestBoxCoverageGenerator).
 * Lucee must run with the bundle's execution log, and the pages must be compiled while it is on.
 */
component {

    /**
     * @root       absolute path of the project: the paths of the report are relative to it
     * @mapping    a Lucee mapping that points at root/source, used to load the pages
     * @source     the folder under root that holds the templates
     * @include    folders under root to measure, with a trailing slash (default: the source folder)
     * @exclude    folders under root to leave out, with a trailing slash (vendored code, for one)
     */
    function init(
        required string root,
        required string mapping,
        string source = "src",
        array include = [],
        array exclude = []
    ) {
        variables.root = normalize(createObject("java", "java.io.File").init(arguments.root).getCanonicalPath()) & "/";
        variables.source = reReplace(normalize(arguments.source), "^/|/$", "", "all");
        variables.mapping = arguments.mapping;
        variables.include = arrayLen(arguments.include) ? arguments.include : [variables.source & "/"];
        variables.exclude = arguments.exclude;
        variables.java = createObject("java", "io.github.xdecock.luceecoverage.Coverage");
        variables.scriptShift = scriptOffsetShift();
        return this;
    }

    function begin() {
        variables.java.start();
    }

    /**
     * Stops recording, measures every template of the included folders and writes the reports (standalone use, without TestBox).
     * @return struct: files, executable, covered, percent, skipped (templates that could not be measured)
     */
    struct function report(required string outputDir, boolean withOffsets = false) {
        variables.java.stop();
        var result = measure();
        return write(result.files, result.skipped, arguments.outputDir, true, arguments.withOffsets);
    }

    /**
     * Loads every template and combines what ran with what can run.
     *
     * @filter closure(relative path) -> boolean; defaults to the include/exclude folders
     * @return struct: files (array of {file, path, lines, offsets, executable, covered}), skipped (array of {file, reason});
     *         offsets maps each statement's source offset to its hits (see offsetsJson())
     */
    struct function measure(any filter) {
        var accept = isNull(arguments.filter) ? variables.isMeasured : arguments.filter;
        var psi = createObject("java", "lucee.runtime.PageSourceImpl");
        var pc = getPageContext();
        var measured = [];
        var skipped = [];
        var seen = {};

        for (var file in directoryList(variables.root & variables.source, true, "path", "*.cf?")) {
            var path = normalize(createObject("java", "java.io.File").init(file).getCanonicalPath());
            var relative = replace(path, variables.root, "");
            // The canonical path keeps a file once when the folder is also reachable through a symlink.
            if (structKeyExists(seen, path) || !accept(relative)) {
                continue;
            }
            seen[path] = true;
            try {
                var page = psi.best(pc.getPageSources(variables.mapping & "/" & mid(relative, len(variables.source) + 2))).loadPage(pc, false);
                var javaOffsets = variables.java.offsetHits(page.getClass(), path, variables.scriptShift);
                var javaLines = variables.java.lineHitsFromOffsets(path, javaOffsets);
            } catch (any e) {
                // e.g. "Method too large": the instrumented page exceeds the JVM's 64 KB method limit.
                skipped.append({"file": relative, "reason": left(e.message, 160)});
                continue;
            }
            // A plain struct: bracket access with a number on the Java map would look for a String key.
            var lines = {};
            var covered = 0;
            for (var entry in javaLines.entrySet()) {
                lines[toString(entry.getKey())] = entry.getValue();
                if (entry.getValue() > 0) covered++;
            }
            // Ordered, so offsets.json lists the statements in source order.
            var offsets = structNew("ordered");
            for (var entry in javaOffsets.entrySet()) {
                offsets[toString(entry.getKey())] = entry.getValue();
            }
            measured.append({"file": relative, "path": path, "lines": lines, "offsets": offsets, "executable": structCount(lines), "covered": covered});
        }
        return {"files": measured, "skipped": skipped};
    }

    /**
     * Writes cobertura.xml and summary.txt (and index.html, offsets.json when asked) from measured files.
     */
    struct function write(required array measured, required array skipped, required string outputDir, boolean withHtml = false, boolean withOffsets = false) {
        var summary = summarize(arguments.measured, arguments.skipped);
        if (!directoryExists(arguments.outputDir)) {
            directoryCreate(arguments.outputDir, true);
        }
        fileWrite(arguments.outputDir & "/cobertura.xml", cobertura(arguments.measured, summary));
        fileWrite(arguments.outputDir & "/summary.txt", summaryText(summary));
        if (arguments.withHtml) {
            fileWrite(arguments.outputDir & "/index.html", html(arguments.measured, summary));
        }
        if (arguments.withOffsets) {
            fileWrite(arguments.outputDir & "/offsets.json", offsetsJson(arguments.measured));
        }
        return summary;
    }

    /**
     * Turns the data TestBox collected (its coverage query) into the shape write() takes.
     */
    array function filesFromQuery(required query data) {
        var files = [];
        for (var row in arguments.data) {
            var lines = {};
            var covered = 0;
            for (var line in row.lineData) {
                lines[toString(line)] = row.lineData[line];
                if (row.lineData[line] > 0) covered++;
            }
            files.append({"file": row.relativeFilePath, "path": row.filePath, "lines": lines, "executable": structCount(lines), "covered": covered});
        }
        return files;
    }

    /**
     * The raw data behind the line figures, for tools that need statements rather than lines (branch analysis, which
     * joins them with a parse of the source): per measured file, every statement offset Lucee can report and how many
     * times it ran. Offsets are those of the source file (the script-component shift is already removed) and count
     * characters. Files that came from TestBox's coverage query (filesFromQuery) have no offsets and are left out.
     */
    private string function offsetsJson(required array measured) {
        var files = structNew("ordered");
        for (var file in arguments.measured.sort(function(a, b) { return compare(a.file, b.file); })) {
            if (structKeyExists(file, "offsets")) {
                files[file.file] = {"path": file.path, "offsets": file.offsets};
            }
        }
        return serializeJSON({"version": 1, "lucee": server.lucee.version, "root": reReplace(variables.root, "/$", ""), "files": files});
    }

    /**
     * Lucee 5 and Lucee 6.0 and 6.1 count the offsets of a script component from an internal script-tag wrapper, 10 characters
     * too far (the length of the opening tag); 6.2 and later are exact (see Coverage.java). Other versions are untested: the integration test
     * (a script component with a branch that never runs) fails when a version needs another value.
     */
    private numeric function scriptOffsetShift() {
        var version = listToArray(server.lucee.version, ".");
        var major = val(version[1]);
        var minor = arrayLen(version) > 1 ? val(version[2]) : 0;
        return (major < 6 || (major == 6 && minor < 2)) ? 10 : 0;
    }

    private boolean function isMeasured(required string relative) {
        for (var folder in variables.exclude) {
            if (relative.startsWith(folder)) return false;
        }
        for (var folder in variables.include) {
            if (relative.startsWith(folder)) return true;
        }
        return false;
    }

    private struct function summarize(required array measured, required array skipped) {
        var executable = 0;
        var covered = 0;
        for (var file in arguments.measured) {
            executable += file.executable;
            covered += file.covered;
        }
        return {
            "files": arrayLen(arguments.measured),
            "executable": executable,
            "covered": covered,
            "percent": executable ? round(covered / executable * 10000) / 100 : 0,
            "skipped": arguments.skipped
        };
    }

    private string function summaryText(required struct summary) {
        var text = "Total coverage: #numberFormat(summary.percent, '0.00')#%" & chr(10)
            & "#summary.covered# of #summary.executable# executable lines in #summary.files# files" & chr(10);
        for (var skipped in summary.skipped) {
            text &= "SKIPPED #skipped.file#: #skipped.reason#" & chr(10);
        }
        return text;
    }

    private string function cobertura(required array measured, required struct summary) {
        var rate = function(covered, total) { return total ? numberFormat(covered / total, "0.0000") : "1.0000"; };
        var xml = '<?xml version="1.0" encoding="UTF-8"?>' & chr(10)
            & '<coverage line-rate="#rate(summary.covered, summary.executable)#" branch-rate="0" lines-covered="#summary.covered#" lines-valid="#summary.executable#" branches-covered="0" branches-valid="0" complexity="0" version="1" timestamp="#getTickCount()#">' & chr(10)
            & '<sources><source>#xmlFormat(reReplace(variables.root, "/$", ""))#</source></sources><packages>' & chr(10);
        var byPackage = {};
        for (var file in arguments.measured) {
            var pkg = reReplace(file.file, "/[^/]*$", "");
            if (!structKeyExists(byPackage, pkg)) byPackage[pkg] = [];
            byPackage[pkg].append(file);
        }
        for (var pkg in structKeyArray(byPackage).sort("text")) {
            var covered = 0;
            var total = 0;
            for (var file in byPackage[pkg]) {
                covered += file.covered;
                total += file.executable;
            }
            xml &= '<package name="#xmlFormat(pkg)#" line-rate="#rate(covered, total)#" branch-rate="0" complexity="0"><classes>' & chr(10);
            for (var file in byPackage[pkg]) {
                xml &= '<class name="#xmlFormat(file.file)#" filename="#xmlFormat(file.file)#" line-rate="#rate(file.covered, file.executable)#" branch-rate="0" complexity="0"><methods/><lines>';
                for (var line in structKeyArray(file.lines).sort("numeric")) {
                    xml &= '<line number="#line#" hits="#file.lines[line]#" branch="false"/>';
                }
                xml &= '</lines></class>' & chr(10);
            }
            xml &= '</classes></package>' & chr(10);
        }
        return xml & '</packages></coverage>' & chr(10);
    }

    private string function html(required array measured, required struct summary) {
        var rows = arguments.measured.sort(function(a, b) {
            return compare(a.file, b.file);
        });
        var out = '<!DOCTYPE html><html><head><meta charset="utf-8"><title>Coverage</title><style>body{font:14px sans-serif;margin:2em}td,th{padding:2px 10px;text-align:left}td.n{text-align:right}</style></head><body>'
            & '<h1>Coverage #numberFormat(summary.percent, "0.00")#%</h1><p>#summary.covered# of #summary.executable# executable lines, #summary.files# files, #arrayLen(summary.skipped)# skipped.</p><table><tr><th>File</th><th>Covered</th><th>Executable</th><th>%</th></tr>';
        for (var file in rows) {
            out &= '<tr><td>#htmlEditFormat(file.file)#</td><td class="n">#file.covered#</td><td class="n">#file.executable#</td><td class="n">#file.executable ? numberFormat(file.covered / file.executable * 100, "0.0") : "-"#</td></tr>';
        }
        for (var skipped in summary.skipped) {
            out &= '<tr><td>#htmlEditFormat(skipped.file)#</td><td colspan="3">skipped: #htmlEditFormat(skipped.reason)#</td></tr>';
        }
        return out & '</table></body></html>';
    }

    private string function normalize(required string path) {
        return replace(arguments.path, "\", "/", "all");
    }

}
