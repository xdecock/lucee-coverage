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
     * @level      "line" (the default) reports line coverage; "full" adds branch coverage (the decisions whose arms ran), which
     *             parses every source at report time: Lucee 7.0.1.100 or later (statements and expressions), or the Java analysis of the bundle or
     *             the agent on Lucee 5.3 to 7.0.1.50 (the engine's compiler parses; the decisions of the statements, and of the expressions with the agent's =expressions). Recording is the same at both levels.
     * @analysis   who analyses the sources for the branches: "auto" (the default) uses the Java analysis (BranchAnalysis, in the bundle and the
     *             agent) when the engine can parse a source from Java, and the CFML components (Decisions, Expressions, ...) otherwise;
     *             "cfml" always the components (the reference); "java" the Java analysis, or an error. Same answers either way: see docs/java-analysis.md.
     */
    function init(
        required string root,
        required string mapping,
        string source = "src",
        array include = [],
        array exclude = [],
        string level = "line",
        string analysis = "auto"
    ) {
        if (!listFindNoCase("auto,java,cfml", arguments.analysis)) {
            throw(type = "lucee.coverage.analysis", message = 'analysis must be "auto", "java" or "cfml", not "' & arguments.analysis & '"');
        }
        if (!listFindNoCase("line,full", arguments.level)) {
            throw(type = "lucee.coverage.level", message = 'level must be "line" or "full", not "' & arguments.level & '"');
        }
        variables.initArgs = {"root": arguments.root, "mapping": arguments.mapping, "source": arguments.source, "include": arguments.include, "exclude": arguments.exclude, "level": arguments.level, "analysis": arguments.analysis};
        variables.requestId = ""; // set on the instance forRequest() gives: its figures are the ones of that request
        variables.scopes = createObject("java", "java.util.concurrent.ConcurrentHashMap").init(); // by id, case-sensitive like the recorder's ids; threads share it
        variables.level = lcase(arguments.level);
        // one slash at the end: the canonical form of the file system root ("/", "C:\") has one already
        variables.root = reReplace(normalize(createObject("java", "java.io.File").init(arguments.root).getCanonicalPath()), "/+$", "") & "/";
        variables.source = reReplace(normalize(arguments.source), "^/|/$", "", "all");
        variables.mapping = arguments.mapping;
        variables.include = arrayLen(arguments.include) ? arguments.include : [sourceFolder()];
        variables.exclude = arguments.exclude;
        try {
            variables.java = createObject("java", "io.github.xdecock.luceecoverage.Coverage");
        } catch (any e) {
            // Without the recorder (neither the bundle nor the agent) only what works from data is available: see reportFromOffsets()
            variables.java = "";
        }
        // "ok", "absent" (no recorder classes: neither the bundle nor the agent) or "blocked": the class is there but the pages of the engine cannot
        // use it (an agent jar without the boot delegation, on Lucee 7.0.0.294 to 7.0.2.97: any call fails with a NoClassDefFoundError). A feature test: the first call says.
        variables.recorderState = isObject(variables.java) ? "ok" : "absent";
        if (isObject(variables.java)) {
            try {
                variables.java.captureId();
                variables.java.recompileCount(); // the newest method the report calls
            } catch (any e) {
                if (findNoCase("NoClassDefFoundError", e.type & " " & e.message)) {
                    variables.recorderState = "blocked";
                    variables.java = "";
                } else {
                    // a jar of an earlier build still loaded under a newer cfml folder: said now, not as a missing method later
                    throw(type = "lucee.coverage.recorder", message = "The recorder loaded in Lucee is older than this Coverage.cfc: install the jar of the same version and restart Lucee (" & e.message & ")");
                }
            }
        }
        variables.probeFound = {};
        // per-request coverage is the recorder's: there is none without it
        variables.requestsSupported = isObject(variables.java);
        variables.scriptShift = scriptOffsetShift();
        variables.hint = getPageContext().getClass(); // a class of the engine: where the Java analysis finds the parser
        variables.javaAnalysis = "";
        if (lcase(arguments.analysis) != "cfml") {
            try {
                var candidate = createObject("java", "io.github.xdecock.luceecoverage.BranchAnalysis");
                if (candidate.available(variables.hint)) {
                    variables.javaAnalysis = candidate;
                }
            } catch (any e) {
                // an old bundle or agent, or an engine that cannot parse: the CFML analysis
            }
            if (lcase(arguments.analysis) == "java" && !isObject(variables.javaAnalysis)) {
                throw(type = "lucee.coverage.analysis", message = "The Java analysis is not available: it needs the bundle or the agent of this version (and Lucee 5.3 or later)");
            }
        }
        // Lucee before 7.0.0.296 has no astFromPath, and 7.0.0.296 to 7.0.1.50 have one without usable positions (EngineProbe): the Java analysis parses with the engine's compiler (the same analysis, from the tree of the compiler)
        variables.compilerParse = isObject(variables.javaAnalysis) && variables.javaAnalysis.compilerParse(variables.hint);
        if (variables.level == "full") {
            requireParser(); // at the start, not after a whole run has been recorded
        }
        variables.analysed = {};
        variables.analysedCapture = -1;
        return this;
    }

    private any function recorder() {
        if (variables.recorderState == "blocked") {
            throw(type = "lucee.coverage.engine", message = "The recorder cannot run on Lucee " & server.lucee.version & ": the pages of this engine cannot load its classes (NoClassDefFoundError), which is the case for an agent jar without the boot delegation, on Lucee 7.0.0.294 to 7.0.2.97. Use the current agent jar, the bundle's execution log (docs/usage.md), or Lucee 7.0.2.98 or later");
        }
        if (!isObject(variables.java)) {
            throw(type = "lucee.coverage.recorder", message = "The recorder is not loaded: start Lucee with the bundle's execution log or the agent (docs/usage.md)");
        }
        return variables.java;
    }

    // Whether the recorder counts jumps: false without a recorder, which reportFromOffsets() does not need.
    private boolean function countsJumps() {
        return isObject(variables.java) && variables.java.countsJumps();
    }

    function begin() {
        if (len(variables.requestId)) {
            throw(type = "lucee.coverage.requests", message = "begin() starts a new capture, which forgets every request: call it on the Coverage, not on the report of request " & variables.requestId);
        }
        recorder().start();
        if (variables.level == "full") {
            startPreparation();
        }
    }

    // ---- per-request coverage (docs/usage.md#per-request-coverage) ----------------------------------------------------------------------

    private any function requests() {
        if (!variables.requestsSupported) {
            throw(type = "lucee.coverage.requests", message = "This recorder has no per-request coverage: use the bundle or the agent of this version or later");
        }
        return recorder();
    }

    /**
     * Opens the request {@code id} on the current page context (the caller's request): what the request runs from now on is counted for it, and added
     * to the global counters when it ends. Call it, and endRequest(), on the thread of the request, in the same request.
     * @id a string chosen by the caller (a spec, a bundle)
     * @throws lucee.coverage.requests when the recorder has none; java.lang.IllegalStateException when the id is in use by a request that has not ended
     */
    void function beginRequest(required string id) {
        requests().beginRequest(arguments.id, getPageContext());
    }

    /**
     * Ends the request and returns its report: a Coverage that answers lines(), branches(), partialLines(), getBranchesNotMeasured(), measure() and report()
     * for this request alone (see forRequest()). An id that is unknown or expired gives an empty report, not an error. The report is kept until releaseRequest().
     */
    any function endRequest(required string id) {
        requests().endRequest(arguments.id);
        return forRequest(arguments.id);
    }

    /** Frees the report of a request (nothing for an unknown id). */
    void function releaseRequest(required string id) {
        lock name="luceecoverage.scopes" type="exclusive" timeout="60" { // see forRequest()
            requests().releaseRequest(arguments.id);
            variables.scopes.remove(arguments.id);
        }
    }

    /**
     * The same calls, answered for one request: a Coverage with the settings of this one whose lines(), branches(), partialLines(), getBranchesNotMeasured(),
     * measure() and report() read the counters of the request (a running request too: what it has counted so far). A file the request did not run is not in
     * measure() or report(); lines( path ) of such a file answers with 0 hits. Unknown, released or expired ids answer as a request that ran nothing.
     */
    any function forRequest(required string id) {
        // One thread at a time, for Lucee 6.1: it writes the class of a Java method at its first call without the lock its readers take, and on a Map a
        // thread that reads half of it is told "The function [putIfAbsent] does not exist in the Struct" (docs/usage.md#troubleshooting). Serialized, the
        // first calls of this method and of releaseRequest() cannot overlap; the name is the server's, the classes being shared by every instance.
        lock name="luceecoverage.scopes" type="exclusive" timeout="60" {
            var known = createObject("java", "java.util.HashSet").init(requests().requests());
            // the scopes of the ids the recorder no longer knows (released, expired) are let go
            variables.scopes.keySet().retainAll(known);
            if (!known.contains(arguments.id)) {
                // unknown, released or expired: a request that ran nothing, one scope for all of them (none is kept for the id the caller asked about)
                var empty = variables.emptyScope ?: "";
                if (!isObject(empty)) {
                    empty = createObject("component", getMetadata(this).name).init(argumentCollection = variables.initArgs);
                    empty.scopeTo(chr(0) & "no-request", structKeyExists(variables, "prepared") ? variables.prepared : "");
                    variables.emptyScope = empty;
                }
                return empty;
            }
            // a local reference throughout: another thread's call can let the scope of the map go at any time
            var scoped = variables.scopes.get(arguments.id);
            if (isNull(scoped)) {
                var made = createObject("component", getMetadata(this).name).init(argumentCollection = variables.initArgs);
                made.scopeTo(arguments.id, structKeyExists(variables, "prepared") ? variables.prepared : "");
                var first = variables.scopes.putIfAbsent(arguments.id, made);
                return isNull(first) ? made : first;
            }
            return scoped;
        }
    }

    /** For forRequest(): binds this instance to a request, and shares the parse of the sources that the parent prepared. */
    void function scopeTo(required string id, any prepared = "") {
        variables.requestId = arguments.id;
        if (isStruct(arguments.prepared)) {
            variables.prepared = arguments.prepared;
        }
    }

    /** The id of the request the caller runs in ("" outside one; see perRequestAuto() for the ids of automatic requests). */
    string function currentRequest() {
        return requests().currentRequest();
    }

    /** Ids of the reports held, running and finished. */
    array function requestIds() {
        var ids = [];
        for (var id in requests().requests()) {
            ids.append(id);
        }
        return ids;
    }

    /** Switches the automatic mode: every request is counted for itself, with an id of its own (currentRequest()), and ends with its page context, aborted or not. */
    void function perRequestAuto(required boolean on) {
        requests().perRequestAuto(arguments.on);
    }

    /**
     * How many requests (and tasks of running requests) are still running: 0 means the global counters and every report are final, except for the
     * threads that outlived their request (threadsRunning()). While it is above 0 a global
     * read does not include those requests (unless liveGlobalRead( true )).
     */
    numeric function requestsRunning() {
        return requests().requestsRunning();
    }

    /** Whether a global read also adds the requests still running (a count may then be low, never high). Off by default. */
    void function liveGlobalRead(required boolean on) {
        requests().liveGlobalRead(arguments.on);
    }

    /**
     * How many threads are still running after their request ended: a cfthread that is not joined, or one that stays in the background for good. No
     * request waits for them (they are not in requestsRunning()), and reads add what they have counted so far (see withThreads()). 0: no figure can
     * still grow from such a thread.
     */
    numeric function threadsRunning() {
        return requests().threadsRunning();
    }

    /** The same for the threads of one request (0 for an unknown id): while it is above 0 the report of that request may still grow. */
    numeric function requestThreadsRunning(required string id) {
        return requests().requestThreadsRunning(arguments.id);
    }

    /** Whether reads, global and of a request, add what the threads that outlived their request have counted so far. On by default. */
    void function withThreads(required boolean on) {
        requests().withThreads(arguments.on);
    }

    /** The request this instance answers for ("" for the global figures). */
    string function getRequestId() {
        return variables.requestId;
    }

    /**
     * What the branch analysis can do before the run is over, in a thread of its own while the tests run: load every page and
     * parse its source for the decisions (the slow part: the parse itself, AstUtil.astFromPath, is about 0.6 ms a file in a spike, and
     * Expressions.find() alone about 16 ms a file over 163 TestBox files, so the cost is the CFML walk of the AST). Both depend on the sources, not on
     * what ran; only counting the arms needs the hits, and that is quick. analyzeBranches() waits for the thread and uses
     * what it found, and parses itself a file the thread did not reach or whose statements are not the same any more.
     */
    private void function startPreparation() {
        variables.prepared = structNew("synchronized");
        variables.preparation = "luceecoverage-" & createUUID();
        var worker = this;
        var into = variables.prepared;
        var threadName = variables.preparation;
        thread name=threadName action="run" worker=worker into=into {
            try {
                attributes.worker.prepareBranches(attributes.into);
            } catch (any e) {
                // analyzeBranches() parses what is missing and reports what it cannot parse
            }
        }
    }

    /**
     * Parses the decisions of every measured file into {@code into} (path -> {statements, stamp, decisions}). begin() runs it in a
     * thread at the "full" level; it is public for that thread and for a caller that wants to run it itself.
     */
    void function prepareBranches(struct into) {
        requireParser();
        if (isNull(arguments.into)) {
            variables.prepared = variables.prepared ?: structNew("synchronized");
            arguments.into = variables.prepared;
        }
        var finder = new Decisions();
        var inside = new Expressions(); // its own: the state of a parse lives in the instance, and this runs in a thread
        var wantsExpressions = recorder().countsJumps();
        for (var file in measure().files) {
            if (isObject(variables.javaAnalysis)) {
                // The Java analysis keeps what the source says (not the parse): see BranchAnalysis.prepare()
                try {
                    var javaStamp = sourceStamp(file.path);
                    var prepared = variables.javaAnalysis.prepare(variables.hint, file.path, file.offsets, wantsExpressions);
                    if (isNull(prepared.error())) {
                        arguments.into[file.path] = {"statements": structKeyList(file.offsets), "stamp": javaStamp, "java": prepared};
                    }
                } catch (any e) {
                    // analyzeBranches() runs into the same error and reports it
                }
                continue;
            }
            try {
                // The stamp is read before the parse: a file edited during it is parsed again later rather than trusted.
                var stamp = sourceStamp(file.path);
                // One parse for both: it is the slow part.
                var ast = astFromPath(file.path);
                var entry = {"statements": structKeyList(file.offsets), "stamp": stamp, "decisions": finder.find(file.path, file.offsets, ast)};
                if (wantsExpressions) {
                    try {
                        entry["expressions"] = inside.find(file.path, ast);
                        entry["stringExpressions"] = new StringExpressions().lines(ast);
                    } catch (any e) {
                        // analyzeBranches() runs into the same error and reports the file's expressions as not measured
                    }
                }
                arguments.into[file.path] = entry;
            } catch (any e) {
                // analyzeBranches() runs into the same error and reports it
            }
        }
    }

    /**
     * Identifies the version of a source file that was parsed. The statement offsets alone cannot: an edit that keeps them
     * (a changed brace, a comment traded for whitespace) leaves the decisions different.
     */
    private string function sourceStamp(required string path) {
        var info = getFileInfo(arguments.path);
        return info.lastModified.getTime() & ":" & info.size;
    }

    /** How many files the preparation has parsed so far. */
    numeric function preparedFiles() {
        return structKeyExists(variables, "prepared") ? structCount(variables.prepared) : 0;
    }

    private void function awaitPreparation() {
        if (structKeyExists(variables, "preparation")) {
            var name = variables.preparation;
            structDelete(variables, "preparation");
            thread action="join" name=name;
        }
    }

    /**
     * Stops recording, measures every template of the included folders and writes the reports (standalone use, without TestBox).
     * @return struct: files, executable, covered, percent, skipped (templates that could not be measured)
     */
    struct function report(required string outputDir, boolean withOffsets = false, boolean withBranches) {
        // Branch figures follow the level given to init(), unless this call says otherwise.
        arguments.withBranches = arguments.withBranches ?: (variables.level == "full");
        if (arguments.withBranches) {
            requireParser(); // before stopping: a report that cannot be written must not end the recording
        }
        if (!len(variables.requestId)) {
            recorder().stop(); // the report of one request does not stop the recording of the others
        }
        var result = measure();
        var unanalysed = arguments.withBranches ? analyzeBranches(result.files) : [];
        return write(result.files, result.skipped, arguments.outputDir, true, arguments.withOffsets, unanalysed);
    }

    private void function requireParser() {
        if (!canParse()) {
            throw(type = "lucee.coverage.branches", message = "Branch coverage needs Lucee 7.0.1.100 or later (it parses the sources with astFromPath(), whose tree has no usable positions in 7.0.0.296 to 7.0.1.50), or the Java analysis of the bundle or the agent (Lucee 5.3 to 7.0.1.50, which parse with the compiler of the engine)");
        }
    }

    private void function markNotProbed(required struct file) {
        var listed = arguments.file.expressionUnmeasured ?: [];
        for (var unmeasured in listed) {
            unmeasured["reason"] = unmeasured.reason ?: "not-probed";
        }
        if (structKeyExists(arguments.file, "expressionError")) {
            // before what is listed already (the string expressions, with the Java analysis)
            listed.prepend({"line": 1, "expected": 0, "actual": 0, "reason": "not-probed"});
            arguments.file.expressionUnmeasured = listed;
        }
    }

    /** Whether the engine's sources can be parsed: with astFromPath (Lucee 7.0.1.100+), or by the Java analysis from the engine's compiler (Lucee 5.3 to 7.0.1.50). */
    private boolean function canParse() {
        // a fact of the engine, constant once the probe has run: asked a dozen times by capabilities() (getFunctionList() builds a struct of every function each time)
        if (!structKeyExists(variables, "canParseFound")) {
            variables.canParseFound = variables.compilerParse || (hasAstFromPath() && engineProbe().positions);
        }
        return variables.canParseFound;
    }

    /** Whether the engine has the astFromPath function (found once per instance: getFunctionList() is costly). */
    private boolean function hasAstFromPath() {
        if (!structKeyExists(variables, "astFromPathFound")) {
            variables.astFromPathFound = structKeyExists(getFunctionList(), "astFromPath");
        }
        return variables.astFromPathFound;
    }

    /**
     * What the AST of the engine is like (EngineProbe): found once, by parsing a tiny source of ours: positions (the tree can be used: not
     * on Lucee 7.0.0.296, whose root has none, nor on 7.0.0.395, which wraps the file in a cfscript tag) and ternaryDuplicated (LDEV-5977).
     */
    private struct function engineProbe() {
        if (structIsEmpty(variables.probeFound)) {
            try {
                variables.probeFound = isObject(variables.javaAnalysis) ? nativeValue(variables.javaAnalysis.probe(variables.hint)) : new EngineProbe().run();
            } catch (any e) {
                variables.probeFound = new EngineProbe().run(); // a bundle or an agent that predates the probe
            }
        }
        return variables.probeFound;
    }

    // The string expressions (cfloop condition="a and b") have no jump to count: they are listed as not measured, with their reason.
    private void function addStringExpressions(required struct file, required array lines) {
        if (arrayIsEmpty(arguments.lines)) {
            return;
        }
        if (!structKeyExists(arguments.file, "expressionUnmeasured")) {
            arguments.file.expressionUnmeasured = [];
        }
        for (var line in arguments.lines) {
            arguments.file.expressionUnmeasured.append({"line": line, "expected": 0, "actual": 0, "reason": "string-expression"});
        }
        // a line counted by the jumps and listed here is still counted once per entry
        arguments.file.expressionLinesNotMeasured = (arguments.file.expressionLinesNotMeasured ?: 0) + arrayLen(arguments.lines);
    }

    /**
     * Adds the branch figures to measured files: for every decision (if, else if, switch, loop, catch) which of its arms ran
     * (see docs/branch-coverage-design.md). Needs Lucee 7.0.0.296 or later, which can parse a source file (astFromPath()), or the Java analysis, which
     * parses with the engine's compiler on Lucee 5.3 to 7.0.0.295 (the decisions of the statements only: no expressions).
     * A file gets "branches" (see Branches.count()), "branchCovered" and "branchTotal". A line that holds a decision but
     * no statement Lucee logs (an else if) is added to the file's lines, as executable, with the hits of the decision.
     *
     * @return array of {file, reason} for the files that could not be analysed; pass it to write()
     */
    array function analyzeBranches(required array measured) {
        requireParser();
        awaitPreparation();
        var finder = new Decisions();
        var counter = new Branches();
        var expressions = new Expressions();
        var unanalysed = [];
        for (var file in arguments.measured) {
            // the jumps of these figures were counted: by the recorder of this JVM, or by the one that wrote the export they come from
            var jumpsCounted = countsJumps() || (file.expressionsCounted ?: false);
            if (!structKeyExists(file, "offsets")) {
                unanalysed.append({"file": file.file, "reason": "no statement offsets (coverage collected by TestBox)"});
                continue;
            }
            var recorded = structKeyExists(file, "fromExport") ? otherReading(file) : "";
            if (len(recorded)) {
                unanalysed.append(analyzeAsRecorded(file, recorded), true);
                continue;
            }
            var found = structKeyExists(variables, "prepared") ? variables.prepared[file.path] ?: "" : "";
            var current = isStruct(found) && found.stamp == sourceStamp(file.path);
            // A class the agent could not probe is analysed with no jump at all: the statements with a decision inside an expression are then
            // the ones that do not match, which is the list of what is missing.
            var notProbed = file.expressionsNotProbed ?: false;
            var withJumps = notProbed || structKeyExists(file, "jumps");
            var jumpList = withJumps && !notProbed ? file.jumps : [];
            if (isObject(variables.javaAnalysis)) {
                var one = {};
                try {
                    if (current && structKeyExists(found, "java") && found.statements == structKeyList(file.offsets)) {
                        one = nativeValue(variables.javaAnalysis.analyse(variables.hint, file.path, file.offsets, jumpList, withJumps, jumpsCounted, found.java));
                    } else {
                        one = nativeValue(variables.javaAnalysis.analyse(variables.hint, file.path, file.offsets, jumpList, withJumps, jumpsCounted));
                    }
                } catch (any e) {
                    unanalysed.append({"file": file.file, "reason": left(e.message, 160)});
                    continue;
                }
                if (structKeyExists(one, "error")) {
                    unanalysed.append({"file": file.file, "reason": one.error});
                    continue;
                }
                for (var key in ["expressionUnmeasured", "expressionLinesNotMeasured", "expressionError"]) {
                    if (structKeyExists(one, key)) {
                        file[key] = one[key];
                    }
                }
                if (notProbed) {
                    markNotProbed(file);
                }
                file.branches = one.branches;
                file.branchCovered = one.branchCovered;
                file.branchTotal = one.branchTotal;
                file.unloggedLines = one.unloggedLines;
                for (var candidate in one.lineCandidates) {
                    if (!structKeyExists(file.lines, candidate.line)) {
                        file.lines[toString(candidate.line)] = candidate.hits;
                        file.executable++;
                        if (candidate.hits > 0) file.covered++;
                    }
                }
                continue;
            }
            try {
                var parsed = current && found.statements == structKeyList(file.offsets) ? found.decisions : finder.find(file.path, file.offsets);
                var counted = counter.count(parsed, file.offsets);
                var decisions = counter.measurable(counted);
                file.unloggedLines = counter.unloggedLines(counted);
            } catch (any e) {
                unanalysed.append({"file": file.file, "reason": left(e.message, 160)});
                continue;
            }
            if (withJumps) {
                // Its own try: a source the expression analysis does not understand keeps the branches of its statements.
                try {
                    var expected = current && structKeyExists(found, "expressions") ? found.expressions : expressions.find(file.path);
                    var inside = expressions.count(expected, jumpList);
                    decisions.append(inside.decisions, true);
                    file.expressionLinesNotMeasured = arrayLen(inside.unmeasured);
                    file.expressionUnmeasured = inside.unmeasured;
                } catch (any e) {
                    // every line that has a jump is a line whose expression branches are not measured
                    var jumpLines = {};
                    for (var jump in jumpList) {
                        jumpLines[toString(jump["line"])] = true;
                    }
                    file.expressionLinesNotMeasured = structCount(jumpLines);
                    file.expressionUnmeasured = [];
                    file.expressionError = left(e.message, 160);
                }
            }
            if (notProbed) {
                markNotProbed(file);
            }
            if (jumpsCounted) {
                try {
                    addStringExpressions(file, current && structKeyExists(found, "stringExpressions") ? found.stringExpressions : new StringExpressions().lines(astFromPath(file.path)));
                } catch (any e) {
                    // the file keeps the figures of the jumps
                }
            }
            file.branches = sortDecisions(decisions);
            file.branchCovered = 0;
            file.branchTotal = 0;
            for (var decision in decisions) {
                file.branchCovered += decision.covered;
                file.branchTotal += decision.total;
                if (decision.total && !structKeyExists(file.lines, decision.line)) {
                    var hits = decision.reached;
                    if (hits < 0) {
                        hits = 0;
                        for (var arm in decision.arms) hits = max(hits, arm.hits);
                    }
                    file.lines[toString(decision.line)] = hits;
                    file.executable++;
                    if (hits > 0) file.covered++;
                }
            }
        }
        return unanalysed;
    }

    /**
     * The charset a file of an export was recorded with, when this engine does not read the file with it, "" when it does: the analysis parses
     * the source as this engine reads it, and the offsets of the export are those of the recorded reading (no "charset" key: UTF-8, or a file that
     * every charset reads alike). An engine that cannot say which charset it reads the file with counts as one that reads it otherwise.
     */
    private string function otherReading(required struct file) {
        var how = {};
        var here = new SourceText().charsetOf(arguments.file.path, fileReadBinary(arguments.file.path), how);
        here = len(here) ? here : "UTF-8";
        var recorded = arguments.file.charset ?: "";
        recorded = len(recorded) ? recorded : "UTF-8";
        return compareNoCase(here, recorded) == 0 && !structKeyExists(how, "assumed") ? "" : recorded;
    }

    /**
     * analyzeBranches() for one file of an export that this engine reads otherwise: it analyses a temporary copy of the source, decoded with the
     * recorded charset and written as UTF-8 with a byte order mark, which every engine reads alike (the mark wins over the template charset and
     * pageencoding) and which counts the same characters. The figures go to the file, under its own path; the copy is deleted. When it cannot be
     * made or parsed, the file keeps its lines and is returned with the reason.
     */
    private array function analyzeAsRecorded(required struct file, required string recorded) {
        var cannot = "recorded as " & arguments.recorded & ", which this engine does not read it as, and it cannot be analysed with that charset";
        // the same extension: it says whether the source is a component, a template or a script
        var copy = getTempDirectory() & "luceecoverage-charset-" & createUUID() & "." & listLast(arguments.file.path, ".");
        try {
            fileWrite(copy, chr(65279) & new SourceText().decode(fileReadBinary(arguments.file.path), arguments.recorded), "utf-8");
            var copied = structCopy(arguments.file);
            copied.path = copy;
            structDelete(copied, "fromExport");
            var failed = analyzeBranches([copied]);
            if (arrayLen(failed)) {
                return [{"file": arguments.file.file, "reason": cannot & ": " & withoutCopy(failed[1].reason, copy, arguments.file.file)}];
            }
            structDelete(copied, "path");
            if (structKeyExists(copied, "expressionError")) {
                copied.expressionError = withoutCopy(copied.expressionError, copy, arguments.file.file);
            }
            structAppend(arguments.file, copied, true);
            return [];
        } catch (any e) {
            return [{"file": arguments.file.file, "reason": cannot & ": " & withoutCopy(left(e.message, 160), copy, arguments.file.file)}];
        } finally {
            if (fileExists(copy)) {
                fileDelete(copy);
            }
        }
    }

    // A message about the copy of a source, about the source: a message that was cut in the middle of the copy's path loses the rest of it.
    private string function withoutCopy(required string message, required string copy, required string name) {
        var text = replace(arguments.message, arguments.copy, arguments.name, "all");
        var cut = find(getTempDirectory(), text);
        return cut ? left(text, cut - 1) & arguments.name : text;
    }

    // ---- the API of the branch provider (docs/usage.md, "Asking for one file") ----

    /** A text the recorder gives, or the fallback for a recorder that predates the method. */
    private string function recorderText(required string name, required string fallback) {
        try {
            return isObject(variables.java) ? invoke(variables.java, arguments.name) : arguments.fallback;
        } catch (any e) {
            return arguments.fallback;
        }
    }

    /** A flag the recorder gives, false for a recorder that predates it (an older agent) or for the bundle. */
    private boolean function recorderFlag(required string name) {
        try {
            return isObject(variables.java) && invoke(variables.java, arguments.name) == true;
        } catch (any e) {
            return false;
        }
    }

    /**
     * What this installation can answer, for a caller that decides what to ask or to show.
     *
     * @return struct: apiVersion (1), branches (the engine parses sources: branches(path) is meaningful; known before a capture),
     *         expressions (the agent counts the jumps, so decisions of &&, ||, ?: and ternaries are there: a fact of the running JVM),
     *         spans (the decisions carry the parts of the source they tell about),
     *         offsets (the spans and the conditions carry offsets, in the coordinates of fileHits( path ).offsets: same as spans, false where branches is false),
     *         exactCounts (true: the counts of expression arms are exact when threads share a jump; false: nothing counts them, or a recorder that predates this, whose counts may then be low),
     *         and, informational and additive (apiVersion stays 1): lucee (the engine's version string), astFromPath (the engine has the
     *         astFromPath function: not a promise that its tree is the one used, see parser), parser ("compiler": the sources are parsed by the engine's own
     *         compiler, Lucee 5.3 to 7.0.1.50; "astFromPath": by the tree of astFromPath, Lucee 7.0.1.100 and later; "none": branches is false) and analysis ("java" or "cfml": the implementation this instance
     *         uses, "auto" resolved when it was created),
     *         pseudoConstructorLogged (the agent logs the statements of a component outside its functions - this.x = 1, variables.x = 1,
     *         property, an if or a cfset in a cfcomponent - so that lines() lists them: true for the agent of this version, false for the bundle, for an
     *         agent started with pseudoconstructor=off, for an engine whose compiler the rewrite did not recognise, and for an older agent, which
     *         never logs them; a pseudo-constructor line counts instantiations, an extends child credits its parent, so it is not comparable with
     *         the count of a function's line; for static blocks and argument defaults see the quirks static-blocks-unlogged and default-arguments-unlogged),
     *         version (the build version of lucee-coverage, "unknown" with a recorder that predates it) and expressionsReason ("" when
     *         expressions is true; else "agent-not-started-with-expressions", "bundle-mode", "no-agent", "engine-without-ast" or "recorder-blocked": why it is false),
     *         recorder ("ok"; "absent": no recorder classes, neither the bundle nor the agent; "blocked": the pages of the engine cannot load them) and
     *         limits (array of fixed words, empty when none; what the figures cannot show: "ternary-spans" the engine's AST has no alternate of its own for a ternary, so the
     *         decisions of a ternary carry no spans, and a statement with a ternary that holds && / || / ?: is not measured; "try-finally-return" the compiler numbers
     *         the abort check of a try / finally with the line of the body's last statement, so the decisions of an expression in a return in the try of a try / finally
     *         are not measured, jump-count-mismatch: Lucee before 7.1.2.81), and
     *         quirks (array of fixed words, informational and additive: what the engine does that explains a surprising figure without making one wrong, see docs/usage.md:
     *         default-arguments-unlogged, do-statement-logged, log-compile-failure, static-blocks-unlogged; a table of builds, EngineTraits, except static-blocks-unlogged and default-arguments-unlogged: present unless the execution probe saw the static block, or the literal default of its control, logged; and log-compile-failure: left out while the agent's fresh-labels rewrite is in effect, see docs/usage.md).
     *         How each is found: branches, parser, recorder and the "ternary-spans" limit are FEATURE tests (the engine parses a tiny source of ours, EngineProbe:
     *         positions on its tree and a ternary whose alternate is its consequent; the recorder's first call), never a version number. The only
     *         version cutoffs are in the messages: the recorder is blocked on Lucee 7.0.0.294 to 7.0.2.97 (an agent jar without the boot delegation), the AST has no usable positions on 7.0.0.296 to 7.0.1.50 (the compiler's tree is used there),
     *         the ternary is wrong before 7.1.2.130 (LDEV-5977). The two exceptions are a table of builds (EngineTraits), because what they tell is how a build compiles, which no probe of ours asks: the limit try-finally-return and the quirks.
     *         astQuirks (array of labels, sorted, informational and additive: the quirks of the position of Lucee's own AST that a static probe found PRESENT on this engine, e.g. ast-extent-trailing-whitespace (fifteen words: the ten of the first probe and ast-else-if-spans-chain, ast-unary-plus-without-node, ast-lowered-tag-shares-extent, ast-parenthesis-not-in-extent, ast-index-literal-as-string);
     *         one that is absent or unknown is left out, an empty array means none found; it explains an AST extent, it never makes a figure wrong, spans and conditions are completed and
     *         trimmed from the text. Present whenever the probe could run (branches true: the tree of astFromPath or of the compiler), absent otherwise; a consumer ignores unknown labels. AstQuirks.labels() / analysis/AstQuirks.java; docs/usage.md).
     *         On Lucee before 7.0.1.100 (no astFromPath, or one whose tree has no usable positions, 7.0.0.296 to 7.0.1.50; the Java analysis parses with the
     *         engine's compiler): branches, spans, offsets and, with the agent started with =expressions, expressions are true as on 7.1, parser is "compiler"
     *         and analysis is "java"; limits has try-finally-return (the one shape that differs from 7.1, a return in the try of a try / finally, is left out per statement, see getBranchesNotMeasured())
     */
    struct function capabilities() {
        var found = {
            "apiVersion": 1,
            "branches": canParse(),
            // a decision inside an expression needs the jumps the agent counts (=expressions) and a tree: astFromPath's, or the compiler's on the engines before it
            "expressions": canParse() && isObject(variables.java) && variables.java.countsJumps(),
            "spans": canParse(),
            // the spans and the conditions carry offsets (0-based UTF-16 units of the file, a byte order mark not counted): wherever the analysis has a tree with positions
            "offsets": canParse(),
            // whether the counts of the arms of an expression (and, or, ternary, elvis) are exact under concurrency: each thread counts in a set of its own (see Coverage.exactCounts())
            "exactCounts": recorderFlag("exactCounts"),
            "lucee": server.lucee.version,
            "astFromPath": hasAstFromPath(),
            // where the tree of the analysis comes from: "compiler" (the engine's own compiler: Lucee 5.3 to 7.0.1.50, whose astFromPath, if any, has no usable positions), "astFromPath" (7.0.1.100 and later), "none" (branches is false)
            "parser": variables.compilerParse ? "compiler" : (canParse() ? "astFromPath" : "none"),
            "analysis": isObject(variables.javaAnalysis) ? "java" : "cfml",
            "pseudoConstructorLogged": recorderFlag("pseudoConstructorLogged"),
            // partialLines( path ) answers: it needs the recorder (the statements' own counts) and nothing of the engine
            "partialLines": isObject(variables.java),
            // per-request coverage: the explicit pair (beginRequest / endRequest) and the automatic mode (perRequestAuto( true )); docs/usage.md
            "perRequest": variables.requestsSupported,
            "perRequestAuto": variables.requestsSupported,
            // which recorder this is: "java" (this one: the bundle's log or the agent, counting in the JVM; absent means java), see docs/usage.md
            "recorderProfile": "java",
            // the unit of every offset and of the columns of spans, conditions and fileHits: UTF-16 code units here ("codepoint" is another engine's)
            "offsetUnit": "utf16",
            // fileHits(path) and recompile(path) answer (the recorder has them, and for recompile the engine's page sources can be flushed one by one)
            "fileHits": recorderFlag("supportsFileHits"),
            "recompile": recorderFlag("supportsRecompile"),
            "version": recorderText("version", "unknown"),
            "expressionsReason": !canParse() ? "engine-without-ast" : (variables.recorderState == "blocked" ? "recorder-blocked" : (!isObject(variables.java) ? "no-agent" : recorderText("expressionsReason", ""))),
            "recorder": variables.recorderState,
            "limits": limits(),
            // what the engine does that explains a surprising figure without making one wrong: informational, additive (a table of builds, EngineTraits)
            // static-blocks-unlogged and default-arguments-unlogged are feature tests (the execution probe), the other words a table of builds
            "quirks": traits().quirks(server.lucee.version, quirkAnswers())
        };
        // the AST quirks the probe found (informational, additive): only where the probe could run
        var astQuirks = astQuirkLabels();
        if (!isNull(astQuirks)) {
            found["astQuirks"] = astQuirks;
        }
        return found;
    }

    /**
     * The labels of the AST position quirks that the static probe found on this engine (AstQuirks): sorted, empty when none was found. Null (so: no astQuirks in
     * capabilities()) when branches is false or the probe could not run (no tree, the parse failed). The probe parses a small source of ours once per JVM
     * (the Java analysis keeps the answer per class loader, the CFML one in the server scope); never throws, never touches another field.
     */
    private any function astQuirkLabels() {
        try {
            if (!canParse()) {
                return;
            }
            if (isObject(variables.javaAnalysis)) {
                var labels = variables.javaAnalysis.astQuirkLabels(variables.hint);
                return isNull(labels) ? javaCast("null", "") : listToArray(arrayToList(labels));
            }
            if (!structKeyExists(server, "luceeCoverageAstQuirks")) {
                var probe = new AstQuirks();
                var run = probe.run();
                server["luceeCoverageAstQuirks"] = structKeyExists(run, "error") ? "" : probe.labels(run);
            }
            return isArray(server.luceeCoverageAstQuirks) ? server.luceeCoverageAstQuirks : javaCast("null", "");
        } catch (any e) {
            return;
        }
    }

    /**
     * What the quirk words that are not a table of builds alone are answered: the execution probe's, and log-compile-failure's, which the agent answers (not a probe,
     * nothing is run): "false" while its fresh-labels rewrite is in effect (recorderFlag freshLabelsActive: on, and no Lucee class refused so far; the bundle, an agent
     * with freshlabels=off, one that refused a class and one that predates the flag say nothing, so the table keeps the word). Read at each call, not kept: it can turn
     * to false after the first compile, once. A copy: the probe's answer is kept per instance.
     */
    private struct function quirkAnswers() {
        var answers = duplicate(execProbe());
        if (recorderFlag("freshLabelsActive")) {
            answers["log-compile-failure"] = "false";
        }
        return answers;
    }

    /**
     * What the execution probe (ExecQuirks) found out about the log of this engine: word -> "true" | "false" | "unknown". Empty when there is no recorder
     * to ask (the words then keep what the table of builds says). The first call in a JVM runs the probe once, in a scratch request that is in no capture
     * (see ExecQuirks); the answer is kept for the JVM.
     */
    private struct function execProbe() {
        if (!isObject(variables.java)) {
            return {};
        }
        // kept per instance once the JVM holds the answer (a probe that could not run is asked again, as before)
        if (structKeyExists(variables, "execProbeFound")) {
            return variables.execProbeFound;
        }
        try {
            var found = new ExecQuirks().run();
            if (!isNull(createObject("java", "io.github.xdecock.luceecoverage.ExecQuirks").cached())) {
                variables.execProbeFound = found;
            }
            return found;
        } catch (any e) {
            return {};
        }
    }

    /** The table of builds (EngineTraits), loaded once per instance: capabilities() asks it twice. */
    private any function traits() {
        if (!structKeyExists(variables, "traitsTable")) {
            variables.traitsTable = new EngineTraits();
        }
        return variables.traitsTable;
    }

    /** What the figures cannot show on this engine, as fixed words (see capabilities() and EngineTraits). */
    private array function limits() {
        // ternary-spans is a feature test (the probe, no version); try-finally-return is a table of builds (EngineTraits)
        var ternaryDuplicated = !variables.compilerParse && canParse() && engineProbe().ternaryDuplicated;
        return traits().limits(server.lucee.version, canParse(), ternaryDuplicated);
    }

    /**
     * The executable lines of a file and how often each ran (0 when never): what is not a key is not executable. The page is loaded
     * here, so the caller needs neither its class nor the offset shift of a script component. A line that holds a decision but no statement
     * is a key too (see analyzeBranches()). Ask after the capture (stop()): the answer is kept until the next start().
     *
     * @path canonical absolute path of the source, under the root and source folder given to init()
     * @return struct: line number (as a string) -> hits; empty for a page that was not instrumented
     * A file whose source is not the one that was recorded (its CRC-32 differs from the recording's) has no valid lines: it is an error, not
     * the recorded lines (contract v2 4.7). fileHits( path ) is the call that still answers for such a file.
     *
     * @throws lucee.coverage.page when the page cannot be loaded (it does not compile, it is too large, the file is not there), or when the source changed since the recording
     */
    struct function lines(required string path, string requestId = "") {
        if (len(arguments.requestId)) {
            return forRequest(arguments.requestId).lines(arguments.path);
        }
        var found = analysisOf(arguments.path);
        if (structKeyExists(found, "error")) {
            throw(type = "lucee.coverage.page", message = found.error);
        }
        if (changedSince(found)) {
            var now = diskHash(found.file.path);
            throw(type = "lucee.coverage.page", message = "The " & staleReason(now, "the recording", found.file.crc32) & ": " & found.file.path);
        }
        return duplicate(found.file.lines);
    }

    /**
     * What the recorder has for one file, from the pages Lucee holds for it, with no page class to give: {offsets: {"<0-based UTF-16 offset, a BOM not
     * counted>": hits}, crc32 (8 lowercase hex of the raw bytes, BOM included, as they were when the capture first recorded the file; "" when
     * they could not be read then; those on disk now when nothing was recorded), instrumented}. One key per counted statement, 0 when it did not run;
     * the hits of every page class of the file are added (several mappings, an inherited component's and a closure's statements). It reads the recorder
     * as it is (a capture in progress, or the last one after stop()), it is not cached and not tied to begin(): see Coverage.fileHits in docs/usage.md.
     * The struct is the recorder's own, with the same keys: this is a thin call so that a CFML caller needs only this component.
     *
     * @return struct: offsets (struct, ordered), lines (struct, line number -> hits), crc32, instrumented
     * @throws lucee.coverage.page when the file is not there, is under no mapping, or does not compile
     */
    struct function fileHits(required string path) {
        if (len(variables.requestId)) {
            throw(type = "lucee.coverage.requests", message = "fileHits() reads the capture, not one request: call it on the Coverage, not on the report of request " & variables.requestId);
        }
        return recorder().fileHits(arguments.path);
    }

    /**
     * Makes the next request of a file read and compile it again whatever Lucee's freshness check says, and drops the hits of its earlier
     * compilation (see Coverage.recompile in docs/usage.md). A path or an array of paths. Needs capabilities().recompile.
     *
     * @return numeric: how many page sources were flushed
     * @throws lucee.coverage.page when a file is under no mapping
     */
    numeric function recompile(required any path) {
        variables.analysed = {}; // what was analysed from the earlier compilation
        return isArray(arguments.path) ? recorder().recompile(arguments.path) : recorder().recompile(toString(arguments.path));
    }

    /**
     * The decisions of one file, in the shape of the contract (docs/usage.md): kind, line, reached, arms, spans, sorted by line then by
     * where they start. A file that never ran gives the same decisions with 0 hits. An empty array, never an error, when the file
     * cannot be analysed (see getBranchesNotMeasured()), when the engine cannot parse sources, and when the source is not the one the
     * capture recorded (its CRC-32 is not the one of the page's recording).
     */
    array function branches(required string path, string requestId = "") {
        if (len(arguments.requestId)) {
            return forRequest(arguments.requestId).branches(arguments.path);
        }
        var found = analysisOf(arguments.path);
        return structKeyExists(found, "decisions") && !changedSince(found) ? found.decisions : [];
    }

    /**
     * The lines of a file that lines() reports as run, where a statement that starts on the same line did not: a one-line function, closure
     * or lambda that was not called (its body is a statement of its own, on the line of the assignment that ran), an if / else or a try /
     * catch written on one line with an arm that did not run. An array of {line, reason, statements, notRun} by line, empty when there is none:
     *   line        the line, as a number: a key of lines() with hits above 0
     *   reason      "statements-not-run" (the only one for now; a consumer ignores a reason it does not know and still has the line)
     *   statements  how many statements start on the line (2 or more)
     *   notRun      how many of them never ran (1 or more, fewer than statements)
     * It says that a statement of the line did not run, not which part of the line it is, and not that the ones that ran ran to their end.
     * Computed from the hits of each statement, with no parse of the source: the same on every engine and for both analyses. Like branches()
     * it is [] (never an error) for a file that cannot be analysed or that changed since the capture, for a page that was not instrumented, and for
     * a capture that dropped hits (the budget of recorded statements was spent: a statement that ran may read 0, so nothing is said).
     */
    array function partialLines(required string path, string requestId = "") {
        if (len(arguments.requestId)) {
            return forRequest(arguments.requestId).partialLines(arguments.path);
        }
        var found = analysisOf(arguments.path);
        // a capture that dropped hits (the budget of recorded statements was spent) reads a statement that ran as one that did not: nothing is said
        if (!structKeyExists(found, "file") || !found.file.instrumented || changedSince(found) || (len(variables.requestId) ? recorder().droppedHits(variables.requestId) : recorder().droppedHits()) > 0) {
            return [];
        }
        var source = new SourceText().decode(fileReadBinary(found.file.path), found.file.charset ?: "");
        if (isObject(variables.javaAnalysis)) {
            return nativeValue(variables.javaAnalysis.partialLines(found.file.offsets, source));
        }
        return new PartialLines().find(found.file.offsets, source);
    }

    /**
     * What the analysis of a file left out, so that no absence reads as "no branch": an array of {line, reason}, empty when nothing was.
     * The reasons are a fixed list:
     *   jump-count-mismatch  the compiled code of the line has jumps the model does not know (a ternary in a finally block, a construct not checked)
     *   string-expression    the && / || is in a string Lucee evaluates at run time (cfloop condition="a and b"): no jump exists
     *   expression-too-long  an expression of the statement nests more than 200 logical operators (ChainLimit.cfc): the decisions inside it are withheld
     *   not-probed           the agent could not add its probes to the compiled page (a method too large for the JVM with them, say): the decisions
     *                        inside expressions, or the line of an argument default that is an expression, are not measured
     *   analysis-failed      the source could not be parsed or walked: every executable line (or every line with a jump) is listed
     *   not-instrumented     the page has statements Lucee would log, but was compiled without the execution log (before the agent, or loaded from
     *                        Lucee's class cache): line 1 stands for the file. A page with nothing executable (an interface, an empty component, a
     *                        component of empty functions, or, for the bundle, of pseudo-constructor assignments only) is not in this list: it has nothing to cover (0 of 0)
     *   compile-error        the page could not be loaded: line 1 stands for the file
     *   pseudo-constructor   an if / else if / switch / loop / try with catch directly in the body of a component, outside its functions: Lucee never logs
     *                        those statements, so the decision has no figure and is not in branches() (its line is not an executable line either); one
     *                        entry per line. A ternary, && or || there is measured from the jumps and is not listed
     *   stale-source         the source is not the one that was recorded (its CRC-32 differs from the recording's): line 1 stands for the file, and it is the
     *                        only entry; branches() and partialLines() are [] and lines() throws lucee.coverage.page (contract v2 4.7)
     */
    array function getBranchesNotMeasured(required string path, string requestId = "") {
        if (len(arguments.requestId)) {
            return forRequest(arguments.requestId).getBranchesNotMeasured(arguments.path);
        }
        var found = analysisOf(arguments.path);
        return changedSince(found) ? [{"line": 1, "reason": "stale-source"}] : found.notMeasured;
    }

    /**
     * The analysis of a file, made on demand and kept until the next capture starts (Coverage.start(), however it was called). It does not
     * depend on report() or measure() having run: it loads the page and reads the recorder itself.
     */
    private struct function analysisOf(required string path) {
        var stamp = recorder().captureId() & "." & recorder().recompileCount();
        var running = false;
        if (len(variables.requestId)) {
            // a request's figures change while it runs: its analysis is kept only once it has ended
            var requestStamp = recorder().requestStamp(variables.requestId);
            running = left(requestStamp, 5) == "live-";
            stamp &= "|" & requestStamp;
        }
        if (running || variables.analysedCapture != stamp) {
            variables.analysed = {};
            variables.analysedCapture = stamp;
        }
        var canonical = normalize(createObject("java", "java.io.File").init(arguments.path).getCanonicalPath());
        if (structKeyExists(variables.analysed, canonical)) {
            var kept = variables.analysed[canonical];
            // an error or a stale source is kept only while the file is the one it was made from: restored or edited again, it is looked at again
            if (!structKeyExists(kept, "onDisk") || kept.onDisk == diskHash(canonical)) {
                return kept;
            }
        }
        var onDisk = diskHash(canonical); // read first: an edit made during the analysis is seen by the next call
        var made = analyseFile(canonical);
        if (structKeyExists(made, "error") || changedSince(made)) {
            made.onDisk = onDisk;
        }
        variables.analysed[canonical] = made;
        return made;
    }

    // Whether the source on disk is not the recorded one: its CRC-32 is not the one the capture noted when it first recorded the file.
    private boolean function changedSince(required struct found) {
        // also for a page that logs nothing now: a file that ran and was emptied since is not the recorded one
        return structKeyExists(arguments.found, "file") && diskHash(arguments.found.file.path) != arguments.found.file.crc32;
    }

    /**
     * Whether a page that logs nothing has statements that Lucee logs when the execution log is on: a statement in the body of a function (a
     * function, a closure, a lambda, a cffunction), or, in a page that is not a component or an interface, any content that is not whitespace.
     * The statements of a component outside its functions (the pseudo-constructor: this.name = "x") count only when the agent logs them
     * (capabilities().pseudoConstructorLogged: the bundle and an agent started with pseudoconstructor=off do not), except functions, the
     * whitespace between tags and import, which stay unlogged; a static { } block with a statement counts (the agent logs it too).
     * When the page cannot be parsed (or the engine cannot parse), true: nothing proves that it is empty.
     */
    private boolean function hasLoggedStatements(required string path) {
        if (!canParse()) {
            return true;
        }
        if (isObject(variables.javaAnalysis)) {
            return variables.javaAnalysis.hasLoggedStatements(variables.hint, arguments.path);
        }
        try {
            var ast = astFromPath(arguments.path);
        } catch (any e) {
            return true;
        }
        var first = arrayLen(ast.body) ? ast.body[1] : {};
        var isClass = (first.type ?: "") == "CFMLTag" && listFindNoCase("component,interface", first.name ?: "");
        if (isClass && first.name == "component" && recorderFlag("pseudoConstructorLogged") && hasPseudoConstructorStatement(first)) {
            return true;
        }
        return isClass ? containsFunctionBody(ast) : hasContent(ast.body);
    }

    // Whether a component has, directly in its body, a statement the agent logs: anything but a function, whitespace between tags, and import; a static { } block counts when it has a statement.
    private boolean function hasPseudoConstructorStatement(required struct component) {
        var block = arguments.component.body ?: {};
        var statements = isStruct(block) && (block.type ?: "") != "BlockStatement" ? [block] : (isStruct(block) ? block.body ?: [] : []);
        for (var statement in statements) {
            var type = statement.type ?: "";
            if (type == "FunctionDeclaration") continue;
            if (type == "BlockStatement") {
                if (hasContent(statement.body ?: [])) return true;
                continue;
            }
            if (type == "CFMLTag" && listFindNoCase("function,import", statement.name ?: "")) continue;
            if (hasContent([statement])) return true;
        }
        return false;
    }

    // Whether some function in the node has a statement in its body. No recursion: an expression can be very deep.
    private boolean function containsFunctionBody(required any node) {
        var todo = [arguments.node];
        while (arrayLen(todo)) {
            var current = todo[arrayLen(todo)];
            arrayDeleteAt(todo, arrayLen(todo));
            if (isArray(current)) {
                for (var child in current) {
                    todo.append(child);
                }
                continue;
            }
            if (!isStruct(current)) {
                continue;
            }
            var type = isSimpleValue(current.type ?: "") ? current.type ?: "" : ""; // a parameter's type is a node
            if (type == "CFMLTag" ? (current.name ?: "") == "function" : reFind("Function|Closure|Lambda|Arrow", type)) {
                var body = current.body ?: {};
                if (isStruct(body) && (body.type ?: "") != "BlockStatement" && structCount(body)) return true; // a lambda's expression
                if (isStruct(body) && hasContent(body.body ?: [])) return true;
            }
            for (var key in current) {
                if (isStruct(current[key]) || isArray(current[key])) todo.append(current[key]);
            }
        }
        return false;
    }

    // Whether statements hold something other than whitespace between tags.
    private boolean function hasContent(required array statements) {
        for (var statement in arguments.statements) {
            var text = (statement.type ?: "") == "ExpressionStatement" && (statement.expression.type ?: "") == "StringLiteral";
            if (!text || len(trim(statement.expression.value ?: "x"))) return true;
        }
        return false;
    }

    // The defaults of arguments the agent could not probe: their lines are not executable lines of the file, and say so here.
    private void function listDefaultsNotLogged(required struct file, required array notMeasured) {
        for (var line in arguments.file.defaultsNotLogged ?: []) {
            arguments.notMeasured.append({"line": line, "reason": "not-probed"});
        }
    }

    private struct function analyseFile(required string path) {
        var result = {"notMeasured": []};
        var relative = replace(arguments.path, variables.root, "");
        if (!arguments.path.startsWith(variables.root & sourceFolder()) || !fileExists(arguments.path)) {
            result.error = "not a source of this project: " & arguments.path;
            result.notMeasured = [{"line": 1, "reason": "compile-error"}];
            return result;
        }
        var one = measureFile(arguments.path, relative);
        if (structKeyExists(one, "skipped")) {
            result.error = one.skipped.reason;
            result.notMeasured = [{"line": 1, "reason": "compile-error"}];
            return result;
        }
        var file = one.file;
        result.file = file;
        result.decisions = [];
        if (!file.instrumented) {
            // No call of the execution log: either the page has nothing to log (nothing to say), or it was compiled without the log.
            // Only the AST can tell (parsed here, not for a page that logs).
            if (hasLoggedStatements(arguments.path)) {
                result.notMeasured = [{"line": 1, "reason": "not-instrumented"}];
            } else {
                listDefaultsNotLogged(file, result.notMeasured);
            }
            return result;
        }
        if (!canParse()) {
            listDefaultsNotLogged(file, result.notMeasured);
            return result;
        }
        if (changedSince(result)) {
            return result; // the source changed while the page was read
        }
        var unanalysed = analyzeBranches([file]);
        if (arrayLen(unanalysed)) {
            for (var line in structKeyArray(file.lines).sort("numeric")) {
                result.notMeasured.append({"line": val(line), "reason": "analysis-failed"});
            }
            return result;
        }
        for (var decision in file.branches) {
            var copy = duplicate(decision);
            copy["spans"] = copy.spans ?: [];
            result.decisions.append(copy);
        }
        listDefaultsNotLogged(file, result.notMeasured);
        for (var line in file.unloggedLines ?: []) {
            result.notMeasured.append({"line": line, "reason": "pseudo-constructor"});
        }
        for (var unmeasured in file.expressionUnmeasured ?: []) {
            result.notMeasured.append({"line": unmeasured.line, "reason": unmeasured.reason ?: "jump-count-mismatch"});
        }
        if (structKeyExists(file, "expressionError")) {
            // the expression analysis failed for the file: every line that has a jump is not measured
            var jumpLines = {};
            for (var jump in file.jumps ?: []) {
                jumpLines[toString(jump["line"])] = true;
            }
            for (var line in structKeyArray(jumpLines).sort("numeric")) {
                result.notMeasured.append({"line": val(line), "reason": "analysis-failed"});
            }
        }
        result.notMeasured.sort(function(a, b) {
            return a.line - b.line;
        });
        return result;
    }

    /** What the Java analysis answers (maps, lists, numbers) as CFML structs and arrays, so that the callers see what the CFML analysis gives. */
    private any function nativeValue(required any value) {
        if (isArray(arguments.value)) {
            var list = [];
            for (var item in arguments.value) {
                list.append(nativeValue(item));
            }
            return list;
        }
        if (isStruct(arguments.value)) {
            var copy = {};
            for (var key in arguments.value) {
                copy[key] = nativeValue(arguments.value[key]);
            }
            return copy;
        }
        return arguments.value;
    }

    /**
     * The decisions of a file in source order: by line, then where their first span starts (a decision with no span, a statement's,
     * is before the expressions of its line), then as they were found. A decision of an expression has no other position.
     */
    private array function sortDecisions(required array decisions) {
        var keyed = [];
        for (var i = 1; i <= arrayLen(arguments.decisions); i++) {
            var spans = arguments.decisions[i].spans ?: [];
            keyed.append({"decision": arguments.decisions[i], "line": arguments.decisions[i].line, "at": arrayLen(spans) ? spans[1].from.line * 100000 + spans[1].from.column : 0, "index": i});
        }
        keyed.sort(function(a, b) {
            if (a.line != b.line) return a.line - b.line;
            if (a.at != b.at) return a.at - b.at;
            return a.index - b.index;
        });
        var sorted = [];
        for (var entry in keyed) {
            sorted.append(entry.decision);
        }
        return sorted;
    }

    /**
     * The mappings of the running request that point at a folder: the application's (this.mappings), the server's, and the component and custom
     * tag ones. The same folder is often reachable through several (/testbox and the webroot's, say), and Lucee compiles a page once per
     * mapping it is reached through, so a page that ran through one is a different class from the one of another. A mapping with only an
     * archive, or whose folder is missing, is left out.
     *
     * @return array of {mapping (the Lucee mapping), virtual, dir (canonical folder with a trailing slash)}, each folder and virtual path once
     */
    private array function mappingFolders() {
        var pc = getPageContext();
        var config = pc.getConfig();
        var found = [];
        var seen = {};
        var getters = [
            [pc.getApplicationContext(), "getMappings"], [config, "getMappings"],
            [pc.getApplicationContext(), "getComponentMappings"], [config, "getComponentMappings"],
            [pc.getApplicationContext(), "getCustomTagMappings"], [config, "getCustomTagMappings"]
        ];
        for (var getter in getters) {
            var mappings = [];
            try {
                mappings = invoke(getter[1], getter[2], []);
            } catch (any e) {
                continue; // an engine without this list, or an application without it
            }
            if (isNull(mappings)) continue;
            for (var mapping in mappings) {
                try {
                    if (!mapping.hasPhysical()) continue;
                    var dir = normalize(createObject("java", "java.io.File").init(mapping.getPhysical().getAbsolutePath()).getCanonicalPath());
                    var key = mapping.getVirtual() & "|" & dir;
                    if (structKeyExists(seen, key)) continue;
                    seen[key] = true;
                    found.append({"mapping": mapping, "virtual": mapping.getVirtual(), "dir": (right(dir, 1) == "/" ? dir : dir & "/")});
                } catch (any e) {
                    // a mapping that cannot say where it is is not a candidate
                }
            }
        }
        return found;
    }

    /**
     * The page classes, other than the one given, that Lucee already holds for a file: one per mapping whose folder contains it and that loaded it.
     * A page that is not loaded cannot have run, so it is not compiled for nothing.
     *
     * @return array of {class, virtual}
     */
    private array function otherPageClasses(required string path, required array folders, required any known) {
        var others = [];
        var seenClasses = {};
        seenClasses[arguments.known.getName() & arguments.known.hashCode()] = true;
        for (var folder in arguments.folders) {
            if (!arguments.path.startsWith(folder.dir)) continue;
            try {
                var candidate = folder.mapping.getPageSource("/" & mid(arguments.path, len(folder.dir) + 1));
                if (!candidate.isLoad()) continue;
                var cls = candidate.getPage().getClass();
                var id = cls.getName() & cls.hashCode();
                if (structKeyExists(seenClasses, id)) continue;
                seenClasses[id] = true;
                others.append({"class": cls, "virtual": folder.virtual});
            } catch (any e) {
                // not reachable through this mapping (an archive, a case difference): not a candidate
            }
        }
        return others;
    }

    /**
     * One template: loads its page and reads what the recorder has for it. When the file's folder is reachable through other mappings of the
     * request and the file was loaded through them too, what the recorder has for each of those classes is added (see otherPageClasses()).
     *
     * @return struct: file ({file, path, lines, offsets, executable, covered, crc32, instrumented, jumps when counted, mappings when several classes}) or skipped ({file, reason})
     */
    private struct function measureFile(required string path, required string relative, array folders = mappingFolders(), boolean listing = false) {
        var psi = createObject("java", "lucee.runtime.PageSourceImpl");
        var pc = getPageContext();
        var path = arguments.path;
        var relative = arguments.relative;
        var viaMappings = [];
        try {
            var page = psi.best(pc.getPageSources(variables.mapping & "/" & mid(relative, len(sourceFolder()) + 1))).loadPage(pc, false);
            var classes = [page.getClass()];
            var others = otherPageClasses(path, arguments.folders, page.getClass());
            if (arrayLen(others)) {
                viaMappings = [variables.mapping];
                for (var other in others) {
                    classes.append(other.class);
                    viaMappings.append(other.virtual);
                }
            }
            if (len(variables.requestId)) {
                // the counters of one request, same shapes as the global ones; a listing leaves out the file the request did not run
                if (arguments.listing && !recorder().requestTouched(classes, path, variables.requestId)) {
                    return {"untouched": true};
                }
                var pageHits = recorder().pageHitsOf(classes, path, variables.scriptShift, variables.requestId);
            } else {
                var pageHits = recorder().pageHitsOf(classes, path, variables.scriptShift);
            }
            var javaJumps = mergedJumps(classes);
            var javaOffsets = pageHits.getOffsets();
            var javaLines = pageHits.getLines();
            // what the agent could not probe: the defaults of arguments, whose lines are then in no figure
            var defaultsNotLogged = [];
            for (var line in pageHits.getDefaultsNotLogged()) {
                defaultsNotLogged.append(line);
            }
            // the jumps of a class the agent could not probe are missing: the file is then not measured inside its expressions
            var notProbedClass = false;
            for (var read in classes) {
                notProbedClass = notProbedClass || recorder().jumpsNotProbed(read);
            }
        } catch (any e) {
            // e.g. "Method too large": the instrumented page exceeds the JVM's 64 KB method limit; or classes of one file that disagree (mergedJumps, pageHitsOf)
            return {"skipped": {"file": relative, "reason": left(e.message, 160)}};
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
        var entry = {"file": relative, "path": path, "lines": lines, "offsets": offsets, "executable": structCount(lines), "covered": covered, "crc32": pageHits.getCrc32(), "instrumented": pageHits.isInstrumented()};
        if (len(pageHits.getCharset())) {
            entry["charset"] = pageHits.getCharset();
        }
        if (pageHits.isCharsetAssumed()) {
            entry["charsetAssumed"] = true;
        }
        if (arrayLen(viaMappings)) {
            entry["mappings"] = viaMappings;
        }
        if (arrayLen(defaultsNotLogged)) {
            entry["defaultsNotLogged"] = defaultsNotLogged;
        }
        if (arrayLen(javaJumps)) {
            // Only when the agent runs with the "expressions" argument (see Expressions.cfc).
            entry["jumps"] = javaJumps;
        }
        if (notProbedClass) {
            entry["expressionsNotProbed"] = true;
        }
        return {"file": entry};
    }

    /**
     * The jumps of every class of a file added jump by jump. The classes come from one source, so the lists are the same length and each jump is at
     * the same line, method and opcode: if they are not, the file is not measured (an exception says so) rather than guessed.
     * A class with no jump (not transformed) adds nothing.
     */
    private array function mergedJumps(required array classes) {
        var merged = [];
        for (var cls in arguments.classes) {
            var jumps = len(variables.requestId) ? recorder().jumps(cls, variables.requestId) : recorder().jumps(cls);
            if (!jumps.size()) continue;
            if (!arrayLen(merged)) {
                for (var jump in jumps) {
                    merged.append(jump);
                }
                continue;
            }
            if (jumps.size() != arrayLen(merged)) {
                throw(type = "lucee.coverage.mappings", message = "the page classes of one file have " & arrayLen(merged) & " and " & jumps.size() & " counted jumps: not compiled from one source");
            }
            for (var i = 1; i <= arrayLen(merged); i++) {
                // bracket access: the maps are Java's, whose keys are case sensitive
                var jump = jumps[i];
                if (jump["line"] != merged[i]["line"] || jump["method"] != merged[i]["method"] || jump["opcode"] != merged[i]["opcode"]) {
                    throw(type = "lucee.coverage.mappings", message = "the jump " & i & " of the page classes of one file is not at the same place (line " & merged[i]["line"] & " and " & jump["line"] & ")");
                }
                var sum = {};
                sum["line"] = merged[i]["line"];
                sum["method"] = merged[i]["method"];
                sum["opcode"] = merged[i]["opcode"];
                sum["fall"] = merged[i]["fall"] + jump["fall"];
                sum["taken"] = merged[i]["taken"] + jump["taken"];
                merged[i] = sum;
            }
        }
        return merged;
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
        var measured = [];
        var skipped = [];
        var seen = {};
        var folders = mappingFolders();

        for (var file in directoryList(variables.root & variables.source, true, "path", function(path) { return reFindNoCase("\.(cfm|cfml|cfc|cfs)$", path) > 0; })) {
            var path = normalize(createObject("java", "java.io.File").init(file).getCanonicalPath());
            var relative = replace(path, variables.root, "");
            // The canonical path keeps a file once when the folder is also reachable through a symlink.
            if (structKeyExists(seen, path) || !accept(relative)) {
                continue;
            }
            seen[path] = true;
            var one = measureFile(path, relative, folders, true);
            if (structKeyExists(one, "untouched")) {
                continue; // a request's report does not list a file it never ran
            }
            if (structKeyExists(one, "skipped")) {
                skipped.append(one.skipped);
                continue;
            }
            if (changedSince(one)) {
                // the recorded offsets are not those of the source on disk: no figure rather than one on the wrong lines
                skipped.append({"file": relative, "reason": "the " & staleReason(diskHash(path), "the recording", one.file.crc32)});
                continue;
            }
            measured.append(one.file);
        }
        return {"files": measured, "skipped": skipped};
    }

    /**
     * The files of an offsets.json (written by report(..., withOffsets = true), possibly by another engine or another machine)
     * in the shape write() takes: the statements are folded into lines with the source read at the "path" of the export.
     * Nothing is recorded or loaded here, so it works on any Lucee, with or without the recorder.
     *
     * @exportPath path of offsets.json
     * @return     array of files (file, path, lines, offsets, jumps when the export has them, executable, covered)
     */
    array function filesFromOffsets(required string exportPath) {
        return readExport(arguments.exportPath).files;
    }

    /**
     * Same as filesFromOffsets(), with the files that were left out: a source that is not there, or that is not the one that was
     * recorded (its CRC-32 is not the one of the export: its offsets would point at other statements).
     *
     * @return struct: files, skipped (array of {file, reason}, the shape write() takes)
     */
    struct function readExport(required string exportPath) {
        var data = deserializeJSON(fileRead(arguments.exportPath, "utf-8"));
        // an export with jumps was recorded by an agent that counted them, whatever this JVM does
        var jumpsCounted = false;
        for (var other in data.files) {
            jumpsCounted = jumpsCounted || structKeyExists(data.files[other], "jumps") || structKeyExists(data.files[other], "expressionsNotProbed");
        }
        var files = [];
        var skipped = [];
        for (var name in structKeyArray(data.files).sort("text")) {
            var export = data.files[name];
            // an export is data from elsewhere: it reads only what is under the root of this instance (canonical, so ".." and links out do not count),
            // and the path that was checked is the one that is read
            var path = pathUnderRoot(export.path);
            if (path == "") {
                skipped.append({"file": name, "reason": "the path of the source in the export is outside the root"});
                continue;
            }
            if (!fileExists(path)) {
                skipped.append({"file": name, "reason": "the source is not at " & path});
                continue;
            }
            var binary = fileReadBinary(path);
            if (structKeyExists(export, "crc32") && sourceHash(binary) != export.crc32) {
                skipped.append({"file": name, "reason": "the " & staleReason(sourceHash(binary), "the export", export.crc32)});
                continue;
            }
            // decoded the way the recorder read it (a byte order mark is not counted by the offsets)
            try {
                var source = new SourceText().decode(binary, export.charset ?: "");
            } catch (any e) {
                skipped.append({"file": name, "reason": "the charset of the export cannot be used: " & left(e.message, 80)});
                continue;
            }
            // where each line starts (the offsets count characters of the file); a line ends at a line feed, a carriage return or both:
            // the carriage returns alone are read as line feeds, which keeps every offset
            source = createObject("java", "java.lang.String").init(source).replaceAll("\r(?!\n)", chr(10));
            var starts = [0];
            var at = source.indexOf(chr(10));
            while (at >= 0) {
                starts.append(at + 1);
                at = source.indexOf(chr(10), at + 1);
            }
            var offsets = structNew("ordered");
            var lines = structNew("ordered");
            var covered = 0;
            var ordered = structKeyArray(export.offsets);
            ordered.sort("numeric");
            var line = 1;
            for (var offset in ordered) {
                offsets[offset] = export.offsets[offset];
                while (line < arrayLen(starts) && starts[line + 1] <= val(offset)) {
                    line++;
                }
                lines[line] = (lines[line] ?: 0) + export.offsets[offset];
            }
            var byLine = {};
            for (var number in lines) {
                byLine[toString(number)] = lines[number];
                if (lines[number] > 0) covered++;
            }
            var entry = {"file": name, "path": path, "lines": byLine, "offsets": offsets, "executable": structCount(byLine), "covered": covered, "fromExport": true};
            for (var key in ["jumps", "expressionsNotProbed", "defaultsNotLogged", "charset", "charsetAssumed"]) {
                if (structKeyExists(export, key)) {
                    entry[key] = export[key];
                }
            }
            if (jumpsCounted) {
                entry["expressionsCounted"] = true;
            }
            files.append(entry);
        }
        return {"files": files, "skipped": skipped};
    }

    // The CRC-32 of the file as it is on disk, or words saying that it is not there (they equal no CRC-32).
    private string function diskHash(required string path) {
        return fileExists(arguments.path) ? sourceHash(fileReadBinary(arguments.path)) : "none: the file is not there";
    }

    // Why a file's figures are not given: the CRC-32 on disk, and the one the figures belong to ("" when the file could not be read at the recording).
    private string function staleReason(required string now, required string holder, required string recorded) {
        return "source is not the one that was recorded (CRC-32 " & arguments.now & ", " & arguments.holder & " has " & (len(arguments.recorded) ? arguments.recorded : "none: the file could not be read") & ")";
    }

    // A quick checksum, to tell that a source is not the one that was recorded (not a protection against anyone).
    private string function sourceHash(required binary content) {
        var crc = createObject("java", "java.util.zip.CRC32").init();
        crc.update(arguments.content);
        return right("00000000" & createObject("java", "java.lang.Long").toHexString(crc.getValue()), 8);
    }

    /**
     * The reports (cobertura.xml, summary.txt, index.html) of an offsets.json, the way report() writes them for a run: for
     * a recording made where the execution log could not be used (see docs/usage.md). With branches the analysis needs Lucee 7.0.0.296+, or the Java analysis (statements only) before.
     * The paths of the report are relative to the root given to init(); the sources must be at the "path" of the export.
     */
    struct function reportFromOffsets(required string exportPath, required string outputDir, boolean withBranches = false) {
        if (arguments.withBranches) {
            requireParser();
        }
        var read = readExport(arguments.exportPath);
        var unanalysed = arguments.withBranches ? analyzeBranches(read.files) : [];
        return write(read.files, read.skipped, arguments.outputDir, true, false, unanalysed);
    }

    /**
     * Writes cobertura.xml and summary.txt (and index.html, offsets.json when asked) from measured files.
     * Branch figures are written for the files that analyzeBranches() went through; unanalysed is what it returned.
     */
    struct function write(required array measured, required array skipped, required string outputDir, boolean withHtml = false, boolean withOffsets = false, array unanalysed = []) {
        var summary = summarize(arguments.measured, arguments.skipped, arguments.unanalysed);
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
                files[file.file] = {"path": file.path, "crc32": file.crc32 ?: sourceHash(fileReadBinary(file.path)), "offsets": file.offsets};
                // "jumps": the counts of the conditional jumps, when the agent ran with "expressions" (see Expressions.cfc); the two others
                // only when the agent could not probe the page
                for (var key in ["jumps", "expressionsNotProbed", "defaultsNotLogged", "charset", "charsetAssumed"]) {
                    if (structKeyExists(file, key)) {
                        files[file.file][key] = file[key];
                    }
                }
            }
        }
        var data = {"version": 1, "lucee": server.lucee.version, "root": rootFolder(), "files": files};
        // the engine that parses the sources again (offsets-to-report) must read them with the same default
        var template = getPageContext().getConfig().getTemplateCharset().toString();
        if (template != "UTF-8") {
            data["templateCharset"] = template;
        }
        return serializeJSON(data);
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

    // The source folder as the start of a relative path: "src/", or nothing when the templates are under the root itself (source = "").
    private string function sourceFolder() {
        return len(variables.source) ? variables.source & "/" : "";
    }

    // The root as a folder's path: without the slash at the end, which only the root of a file system ("/", "C:/") keeps.
    private string function rootFolder() {
        var folder = reReplace(variables.root, "/$", "");
        return len(folder) && right(folder, 1) != ":" ? folder : variables.root;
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

    private struct function summarize(required array measured, required array skipped, array unanalysed = []) {
        var executable = 0;
        var covered = 0;
        var branchCovered = 0;
        var branchTotal = 0;
        var analysed = false;
        var expressionsCounted = false;
        var expressionLines = 0;
        var notProbed = [];
        var charsetAssumed = [];
        for (var file in arguments.measured) {
            if (file.charsetAssumed ?: false) {
                charsetAssumed.append(file.file);
            }
            if ((file.expressionsNotProbed ?: false) || structKeyExists(file, "defaultsNotLogged")) {
                notProbed.append(file.file);
            }
            executable += file.executable;
            covered += file.covered;
            if (structKeyExists(file, "expressionLinesNotMeasured")) {
                expressionsCounted = true;
                expressionLines += file.expressionLinesNotMeasured;
            }
            if (structKeyExists(file, "branches")) {
                analysed = true;
                branchCovered += file.branchCovered;
                branchTotal += file.branchTotal;
            }
        }
        var summary = {
            "files": arrayLen(arguments.measured),
            "executable": executable,
            "covered": covered,
            "percent": executable ? round(covered / executable * 10000) / 100 : 0,
            "skipped": arguments.skipped,
            // Hits the recorder had no room for (see Coverage.setMaxEntries): above 0 the figures are short.
            "dropped": !isObject(variables.java) ? 0 : (len(variables.requestId) ? variables.java.droppedHits(variables.requestId) : variables.java.droppedHits()),
            // Hits recorded where the loaded page has no statement (see Coverage.staleHits): an edit during the capture, or an unknown shape.
            "stale": isObject(variables.java) ? variables.java.staleHits() : 0
        };
        if (arrayLen(notProbed)) {
            // files the agent could not probe in full (see the reason not-probed of getBranchesNotMeasured)
            notProbed.sort("text");
            summary["notProbed"] = notProbed;
        }
        if (arrayLen(charsetAssumed)) {
            // files whose charset the engine could not say (the stderr of the JVM says why)
            charsetAssumed.sort("text");
            summary["charsetAssumed"] = charsetAssumed;
        }
        if (analysed || arrayLen(arguments.unanalysed)) {
            summary["branches"] = {
                "covered": branchCovered,
                "total": branchTotal,
                "percent": branchTotal ? round(branchCovered / branchTotal * 10000) / 100 : 0,
                "unanalysed": arguments.unanalysed
            };
            if (expressionsCounted) {
                // lines with a ternary, && or ||, whose jumps could not be matched with the source (see Expressions.cfc)
                summary.branches["expressionLinesNotMeasured"] = expressionLines;
            }
        }
        return summary;
    }

    private string function summaryText(required struct summary) {
        var text = "Total coverage: #numberFormat(summary.percent, '0.00')#%" & chr(10)
            & "#summary.covered# of #summary.executable# executable lines in #summary.files# files" & chr(10);
        if (structKeyExists(summary, "branches")) {
            text &= "Branch coverage: #numberFormat(summary.branches.percent, '0.00')#%" & chr(10)
                & "#summary.branches.covered# of #summary.branches.total# branches" & chr(10);
            if (structKeyExists(summary.branches, "expressionLinesNotMeasured")) {
                text &= "#summary.branches.expressionLinesNotMeasured# lines with expression branches could not be measured" & chr(10);
            }
            for (var file in summary.branches.unanalysed) {
                text &= "BRANCHES NOT ANALYSED #file.file#: #file.reason#" & chr(10);
            }
        }
        if (summary.dropped > 0) {
            var spent = len(variables.requestId) ? "the budget of the request was spent (raise it with -Dlucee.coverage.maxRequestEntries)" : "the budget of #variables.java.budgetSpent()# statements was spent (raise it with -Dlucee.coverage.maxEntries)";
            text &= "WARNING #summary.dropped# hits were not recorded: #spent#" & chr(10);
        }
        if (summary.stale > 0) {
            text &= "WARNING #summary.stale# recorded hits are not in the figures: the loaded page has no statement at their offset (a file changed during the capture, or a statement shape this tool does not list)" & chr(10);
        }
        for (var skipped in summary.skipped) {
            text &= "SKIPPED #skipped.file#: #skipped.reason#" & chr(10);
        }
        for (var name in summary.notProbed ?: []) {
            text &= "NOT PROBED #name#: the agent could not add its probes to the compiled page, figures are missing (getBranchesNotMeasured)" & chr(10);
        }
        for (var name in summary.charsetAssumed ?: []) {
            text &= "WARNING #name#: the engine could not say which charset it reads this file with, one was assumed: the lines of non-ASCII text may be off" & chr(10);
        }
        return text;
    }

    private string function cobertura(required array measured, required struct summary) {
        var rate = function(covered, total) { return total ? numberFormat(covered / total, "0.0000") : "1.0000"; };
        // branch-rate is "0" (as before branches existed) when there is no branch to count: not analysed, or none found
        var branchRate = function(covered, total) { return total ? rate(covered, total) : "0"; };
        var branchCovered = structKeyExists(summary, "branches") ? summary.branches.covered : 0;
        var branchTotal = structKeyExists(summary, "branches") ? summary.branches.total : 0;
        var xml = createObject("java", "java.lang.StringBuilder").init();
        xml.append('<?xml version="1.0" encoding="UTF-8"?>' & chr(10)
            & '<coverage line-rate="#rate(summary.covered, summary.executable)#" branch-rate="#branchRate(branchCovered, branchTotal)#" lines-covered="#summary.covered#" lines-valid="#summary.executable#" branches-covered="#branchCovered#" branches-valid="#branchTotal#" complexity="0" version="1" timestamp="#getTickCount()#">' & chr(10)
            & '<sources><source>#xmlFormat(rootFolder())#</source></sources><packages>' & chr(10));
        var byPackage = {};
        for (var file in arguments.measured) {
            var pkg = reReplace(file.file, "/[^/]*$", "");
            if (!structKeyExists(byPackage, pkg)) byPackage[pkg] = [];
            byPackage[pkg].append(file);
        }
        for (var pkg in structKeyArray(byPackage).sort("text")) {
            var covered = 0;
            var total = 0;
            var pkgBranchCovered = 0;
            var pkgBranchTotal = 0;
            for (var file in byPackage[pkg]) {
                covered += file.covered;
                total += file.executable;
                pkgBranchCovered += file.branchCovered ?: 0;
                pkgBranchTotal += file.branchTotal ?: 0;
            }
            xml.append('<package name="#xmlFormat(pkg)#" line-rate="#rate(covered, total)#" branch-rate="#branchRate(pkgBranchCovered, pkgBranchTotal)#" complexity="0"><classes>' & chr(10));
            for (var file in byPackage[pkg]) {
                xml.append('<class name="#xmlFormat(file.file)#" filename="#xmlFormat(file.file)#" line-rate="#rate(file.covered, file.executable)#" branch-rate="#branchRate(file.branchCovered ?: 0, file.branchTotal ?: 0)#" complexity="0"><methods/><lines>');
                var branches = branchesByLine(file);
                for (var line in structKeyArray(file.lines).sort("numeric")) {
                    if (structKeyExists(branches, line)) {
                        var b = branches[line];
                        xml.append('<line number="#line#" hits="#file.lines[line]#" branch="true" condition-coverage="#percent(b.covered, b.total)# (#b.covered#/#b.total#)"><conditions>');
                        for (var i = 1; i <= arrayLen(b.arms); i++) {
                            xml.append('<condition number="#i - 1#" type="jump" coverage="#b.arms[i] ? "100" : "0"#%"/>');
                        }
                        xml.append('</conditions></line>');
                    } else {
                        xml.append('<line number="#line#" hits="#file.lines[line]#" branch="false"/>');
                    }
                }
                xml.append('</lines></class>' & chr(10));
            }
            xml.append('</classes></package>' & chr(10));
        }
        xml.append('</packages></coverage>' & chr(10));
        return xml.toString();
    }

    private string function html(required array measured, required struct summary) {
        var rows = arguments.measured.sort(function(a, b) {
            return compare(a.file, b.file);
        });
        var out = '<!DOCTYPE html><html><head><meta charset="utf-8"><title>Coverage</title><style>body{font:14px sans-serif;margin:2em}td,th{padding:2px 10px;text-align:left}td.n{text-align:right}</style></head><body>'
            & '<h1>Coverage #numberFormat(summary.percent, "0.00")#%</h1><p>#summary.covered# of #summary.executable# executable lines, #summary.files# files, #arrayLen(summary.skipped)# skipped.</p>';
        var withBranches = structKeyExists(summary, "branches");
        if (withBranches) {
            out &= '<p>Branches: #numberFormat(summary.branches.percent, "0.00")#%, #summary.branches.covered# of #summary.branches.total# (one per arm of each if, switch, loop and catch).</p>';
            for (var file in summary.branches.unanalysed) {
                out &= '<p>Branches not analysed in #htmlEditFormat(file.file)#: #htmlEditFormat(file.reason)#</p>';
            }
        }
        out &= '<table><tr><th>File</th><th>Covered</th><th>Executable</th><th>%</th>#withBranches ? "<th>Branches covered</th><th>Branches</th><th>Branch %</th>" : ""#</tr>';
        for (var file in rows) {
            out &= '<tr><td>#htmlEditFormat(file.file)#</td><td class="n">#file.covered#</td><td class="n">#file.executable#</td><td class="n">#file.executable ? numberFormat(file.covered / file.executable * 100, "0.0") : "-"#</td>';
            if (withBranches) {
                out &= structKeyExists(file, "branches")
                    ? '<td class="n">#file.branchCovered#</td><td class="n">#file.branchTotal#</td><td class="n">#file.branchTotal ? numberFormat(file.branchCovered / file.branchTotal * 100, "0.0") : "-"#</td>'
                    : '<td class="n">-</td><td class="n">-</td><td class="n">-</td>';
            }
            out &= '</tr>';
        }
        for (var skipped in summary.skipped) {
            out &= '<tr><td>#htmlEditFormat(skipped.file)#</td><td colspan="#withBranches ? 6 : 3#">skipped: #htmlEditFormat(skipped.reason)#</td></tr>';
        }
        return out & '</table></body></html>';
    }

    /**
     * The decisions of a file by line: how many of the arms ran and which (one boolean per measurable arm, in source order).
     * Several decisions on a line add up. Lines without a measurable decision are not in the result.
     */
    private struct function branchesByLine(required struct file) {
        var byLine = {};
        for (var decision in arguments.file.branches ?: []) {
            if (!decision.total) continue;
            var key = toString(decision.line);
            if (!structKeyExists(byLine, key)) byLine[key] = {"covered": 0, "total": 0, "arms": []};
            byLine[key].covered += decision.covered;
            byLine[key].total += decision.total;
            for (var arm in decision.arms) {
                if (arm.measurable) byLine[key].arms.append(arm.hits > 0);
            }
        }
        return byLine;
    }

    private string function percent(required numeric covered, required numeric total) {
        return round(arguments.covered / arguments.total * 100) & "%";
    }

    /**
     * The canonical path of a path inside the root of this instance (compared with the separator, so /root2 is not under /root), "" for any
     * other. Only an absolute file system path is taken: CFML reads a relative one against the folder of the template and one with a scheme
     * (ram://, zip://, http://) from that resource, neither of which is what java.io.File would check.
     */
    private string function pathUnderRoot(required string path) {
        try {
            var file = createObject("java", "java.io.File").init(arguments.path);
            if (!file.isAbsolute() || find("://", arguments.path)) {
                return "";
            }
            var canonical = file.getCanonicalPath();
        } catch (any e) {
            return "";
        }
        return normalize(canonical).startsWith(variables.root) ? canonical : "";
    }

    private string function normalize(required string path) {
        return replace(arguments.path, "\", "/", "all");
    }

}
