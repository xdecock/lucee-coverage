/**
 * What the AST of the running engine is like, found by parsing a tiny source of ours and looking at the tree: a feature test, so that no
 * version number is needed to know what the analysis can do on a Lucee 7.0.x (see docs/usage.md, capabilities()). The reference of
 * analysis/EngineProbe.java: the same rule.
 */
component {

    /** The source that is parsed: one component with one ternary. */
    variables.source = "component { function f(b) { return b ? 1 : 2; } }";

    /**
     * Parses the source with astFromPath and inspects it.
     *
     * @return struct: positions (the tree has the positions the analysis needs), ternaryDuplicated (LDEV-5977: the alternate of a ternary is
     *         its consequent), and error (only when the parse failed: then positions and ternaryDuplicated are false)
     */
    struct function run() {
        if (!structKeyExists(getFunctionList(), "astFromPath")) {
            return {"positions": false, "ternaryDuplicated": false, "error": "no astFromPath"};
        }
        // a folder of its own for the run (not a file by a guessable name in the shared temp directory), removed at the end
        var folder = getTempDirectory() & "lucee-coverage-probe-" & createUUID();
        var file = folder & "/Probe.cfc";
        try {
            directoryCreate(folder);
            fileWrite(file, variables.source);
            return inspect(astFromPath(file));
        } catch (any e) {
            return {"positions": false, "ternaryDuplicated": false, "error": left(e.message, 160)};
        } finally {
            if (directoryExists(folder)) {
                directoryDelete(folder, true);
            }
        }
    }

    /**
     * @ast the parse of the source
     * @return struct: positions (the root has a position, it is not wrapped in a cfscript tag, the ternary and its test and consequent
     *         have offsets) and ternaryDuplicated (the consequent and the alternate start at the same offset)
     */
    struct function inspect(required any ast) {
        var ternary = findTernary(arguments.ast);
        var found = {"positions": false, "ternaryDuplicated": false};
        if (isNull(ternary)) {
            return found;
        }
        found.positions = isStruct(arguments.ast) && offsetOf(arguments.ast) >= 0 && !hasScriptWrapper(arguments.ast)
            && offsetOf(ternary.test ?: "") >= 0 && offsetOf(ternary.consequent ?: "") >= 0;
        found.ternaryDuplicated = offsetOf(ternary.consequent ?: "") >= 0 && offsetOf(ternary.consequent ?: "") == offsetOf(ternary.alternate ?: "");
        return found;
    }

    private numeric function offsetOf(any node) {
        if (isStruct(arguments.node) && structKeyExists(arguments.node, "start") && isStruct(arguments.node.start) && structKeyExists(arguments.node.start, "offset") && isNumeric(arguments.node.start.offset)) {
            return arguments.node.start.offset;
        }
        return -1;
    }

    // Lucee 7.0.0.395 puts a cfscript tag as long as the file in front of the component: the positions of the tree are not the ones of the source
    private boolean function hasScriptWrapper(required struct root) {
        if (!structKeyExists(arguments.root, "body") || !isArray(arguments.root.body)) {
            return false;
        }
        for (var item in arguments.root.body) {
            if (isStruct(item) && isSimpleValue(item.type ?: "") && (item.type ?: "") == "CFMLTag" && isSimpleValue(item.name ?: "") && (item.name ?: "") == "script") {
                return true;
            }
        }
        return false;
    }

    private any function findTernary(any node) {
        if (isStruct(arguments.node)) {
            if (isSimpleValue(arguments.node.type ?: "") && (arguments.node.type ?: "") == "ConditionalExpression") {
                return arguments.node;
            }
            for (var key in arguments.node) {
                var found = findTernary(arguments.node[key]);
                if (!isNull(found)) {
                    return found;
                }
            }
        } else if (isArray(arguments.node)) {
            for (var item in arguments.node) {
                var found = findTernary(item);
                if (!isNull(found)) {
                    return found;
                }
            }
        }
        return;
    }
}
