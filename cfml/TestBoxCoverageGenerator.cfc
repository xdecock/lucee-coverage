/**
 * TestBox coverage generator backed by the io.github.xdecock.luceecoverage bundle instead of FusionReactor's agent.
 * Selected with options.coverage.generator = "luceecoverage.TestBoxCoverageGenerator", which needs the small
 * TestBox patch applied by bin/patch-testbox.sh. TestBox then writes its SonarQube file and code browser from
 * the query returned here.
 *
 * Besides TestBox's own coverage options (pathToCapture, whitelist, blacklist), it reads
 * options.coverage.mapping (required: a mapping that points at pathToCapture/source) and options.coverage.source (default "src").
 */
component extends="testbox.system.coverage.data.CoverageGenerator" {

    /** @options TestBox's coverage options, handed over by the patched CoverageService */
    function init(struct options = {}) {
        variables.options = arguments.options;
        return this;
    }

    boolean function configure() {
        try {
            createObject("java", "io.github.xdecock.luceecoverage.Coverage");
        } catch (any e) {
            return false;
        }
        variables.pathPatternMatcher = new testbox.system.modules.globber.models.PathPatternMatcher();
        return true;
    }

    CoverageGenerator function beginCapture() {
        createObject("java", "io.github.xdecock.luceecoverage.Coverage").start();
        return this;
    }

    CoverageGenerator function endCapture(leaveLineProfilingOn = false) {
        if (!arguments.leaveLineProfilingOn) {
            createObject("java", "io.github.xdecock.luceecoverage.Coverage").stop();
        }
        return this;
    }

    query function generateData(required string pathToCapture, any whitelist = "", any blacklist = "") {
        createObject("java", "io.github.xdecock.luceecoverage.Coverage").stop();
        var allow = isSimpleValue(arguments.whitelist) ? listToArray(arguments.whitelist) : arguments.whitelist;
        var deny = isSimpleValue(arguments.blacklist) ? listToArray(arguments.blacklist) : arguments.blacklist;
        var self = this;
        var measured = new luceecoverage.Coverage(
            root = arguments.pathToCapture,
            mapping = variables.options.mapping,
            source = variables.options.source ?: "src"
        ).measure(function(relative) {
            return self.isPathAllowed(relative, allow, deny);
        });
        // Pages that can't be measured (see Coverage.cfc) are handed to the runner through the request.
        request.coverageSkipped = measured.skipped;

        var data = queryNew(
            "filePath,relativeFilePath,filePathHash,numLines,numCoveredLines,numExecutableLines,percCoverage,lineData,compileError",
            "varchar,varchar,varchar,integer,integer,integer,decimal,object,varchar"
        );
        for (var file in measured.files) {
            var lineData = createObject("java", "java.util.LinkedHashMap").init();
            for (var line in structKeyArray(file.lines).sort("numeric")) {
                // Bracket assignment, as TestBox's own generator does: its reporters read this map with brackets (String keys).
                lineData[line] = file.lines[line];
            }
            queryAddRow(data, {
                filePath: file.path,
                relativeFilePath: file.file,
                filePathHash: hash(file.path),
                numLines: listToArray(reReplace(fileRead(file.path), "\r\n?", chr(10), "all"), chr(10), true).len(),
                numCoveredLines: file.covered,
                numExecutableLines: file.executable,
                percCoverage: file.executable ? file.covered / file.executable : 1,
                // TestBox 7.3 reads this column (a page that does not compile is in request.coverageSkipped instead)
                compileError: ""
            });
            data["lineData"][data.recordCount] = lineData;
        }
        return data;
    }

}
