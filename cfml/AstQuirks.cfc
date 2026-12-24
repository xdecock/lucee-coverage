/**
 * Which position quirks of Lucee's own AST the running engine has, found by parsing a
 * small source of ours (variables.lines, one marked construct per quirk) and comparing what the tree says with what the text says. A feature
 * test: node types, start/end offsets and the probe's own text only, no version number. The reference of analysis/AstQuirks.java: the same rule. capabilities().astQuirks is the labels() of what run() found.
 *
 * The quirks (contract 4.4, "Lucee's own AST quirks"; offsets 0-based, end exclusive):
 *   q1 a node's end includes the blanks after it         q5 `new X()` spans only `new `, a closure starts after `function`
 *   q2 if / for / while / switch start after the keyword q6 a member expression has only its first part
 *   q3 child before parent: `i++ < n` starts at `++`      q7 column is 0-based on line 1, 1-based on the later lines
 *   q4 some nodes have no position (null, callee, block, else-if, do-while start, switch case, object property, var's member)
 * Each is "true" (present), "false" (absent) or "unknown" (the probe cannot tell: the node is missing, the parse failed). The finer findings
 * are in "parts", what was read in "evidence".
 */
component {

    /** The probe: every construct has a marker name (q1a ...) that is found in the tree by its name, and in the text by its spelling. */
    variables.lines = [
        "component { function f( q7n ) { q7a = 1;",
        "        q1a = 0 ;",
        "        q1b = ""s"" ;",
        "        if ( q2a ) {",
        "            q2x = 1;",
        "        }",
        "",
        "        // q2 trailing comment",
        "",
        "        while ( q2w ) { q2y = 1; }",
        "        for ( q2i = 0; q2i < 3; q2i = q2i + 1 ) { q2z = 1; }",
        "        q3a = q3i++ < q3n;",
        "        q4a = null;",
        "        q4b( 1 );",
        "        q8a = q8f( 1 ) ;",
        "        if ( q4c ) { q4x = 1; } else if ( q4d ) { q4y = 1; }",
        "        do { q9z = 1; } while ( q9w );",
        "        switch ( q4s ) { case 1: q4t = 1; break; }",
        "        q4o = { q4k : 1 };",
        "        var q10v = 1;",
        "        q5a = new q5X();",
        "        q5b = function() { return 1; };",
        "        q6a = q6o.q6p.q6q;",
        "        q6b = q6o.q6m( 1 );",
        "        q7b = 1;",
        "    }",
        "}"
    ];

    variables.source = arrayToList(variables.lines, chr(10));

    /** The label of each quirk in capabilities().astQuirks (contract 4.4): the one place of the table here, analysis/AstQuirks.java holds the same one. */
    variables.labelTable = [
        "q1": "ast-extent-trailing-whitespace",
        "q2": "ast-statement-starts-after-keyword",
        "q3": "ast-child-before-parent",
        "q4": "ast-node-without-position",
        "q5": "ast-new-and-closure-span",
        "q6": "ast-member-first-part-only",
        "q7": "ast-column-base-differs",
        "q8": "ast-call-extent-before-semicolon",
        "q9": "ast-do-while-without-start",
        "q10": "ast-var-children-without-position"
    ];

    /**
     * The labels of the quirks the probe found present, sorted: "true" puts a label in; "false", "unknown", a missing key, garbage and every other
     * key (parts, evidence, error) leave it out.
     *
     * @probe what run() or inspect() answers (q1 .. q10 -> "true" | "false" | "unknown")
     * @return array of labels, sorted
     */
    array function labels(struct probe = {}) {
        var present = [];
        for (var quirk in variables.labelTable) {
            if (structKeyExists(arguments.probe, quirk) && isSimpleValue(arguments.probe[quirk]) && arguments.probe[quirk] == "true") {
                present.append(variables.labelTable[quirk]);
            }
        }
        return present.sort("text");
    }

    /** The source that is parsed. */
    string function source() {
        return variables.source;
    }

    /**
     * Parses the source with astFromPath and inspects it. (An engine without astFromPath has no tree here: the Java side reaches the compiler's.)
     *
     * @return struct: q1 .. q7 ("true", "false", "unknown"), parts, evidence, and error (only when the parse failed)
     */
    struct function run() {
        if (!structKeyExists(getFunctionList(), "astFromPath")) {
            return inspect({}, variables.source, "no astFromPath");
        }
        // a folder of its own for the run (not a file by a guessable name in the shared temp directory), removed at the end
        var folder = getTempDirectory() & "lucee-coverage-quirks-" & createUUID();
        var file = folder & "/Probe.cfc";
        try {
            directoryCreate(folder);
            fileWrite(file, variables.source);
            return inspect(astFromPath(file), variables.source, "");
        } catch (any e) {
            return inspect({}, variables.source, left(e.message, 160));
        } finally {
            if (directoryExists(folder)) {
                directoryDelete(folder, true);
            }
        }
    }

    /**
     * @ast    the parse of the source
     * @source the text that was parsed
     * @error  why there is no tree (empty when there is)
     */
    struct function inspect(required any ast, required string source, string error = "") {
        variables.source = arguments.source;
        variables.nodes = [];
        collect(arguments.ast, {}, 0);
        var found = {"q1": "unknown", "q2": "unknown", "q3": "unknown", "q4": "unknown", "q5": "unknown", "q6": "unknown", "q7": "unknown", "q8": "unknown", "q9": "unknown", "q10": "unknown", "parts": {}, "evidence": {}};
        if (len(arguments.error)) {
            found.error = arguments.error;
            return found;
        }
        q1(found);
        q2(found);
        q3(found);
        q4(found);
        q5(found);
        q6(found);
        q7(found);
        q8(found);
        q9(found);
        q10(found);
        return found;
    }

    // ---- the quirks

    private void function q1(required struct found) {
        var right = assigned("q1a");
        var text = sliceOf(right);
        if (!hasSlice(right) || compare(rtrim(text), "0") != 0) {
            note(arguments.found, "q1", "unknown", describe(right));
            return;
        }
        note(arguments.found, "q1", compare(text, rtrim(text)) != 0 ? "true" : "false", describe(right));
        arguments.found.parts["q1String"] = stateOf(hasSlice(assigned("q1b")) ? sliceOf(assigned("q1b")) : "", "q1b", """s""");
    }

    /** the blanks after a node: "true" when the slice is longer than its text, "false" when it is the text, "unknown" when it is neither */
    private string function stateOf(any slice, string name, string text) {
        if (!isSimpleValue(arguments.slice) || !len(arguments.slice)) {
            return "unknown";
        }
        return compare(arguments.slice, arguments.text) == 0 ? "false" : (compare(rtrim(arguments.slice), arguments.text) == 0 ? "true" : "unknown");
    }

    private void function q2(required struct found) {
        var keywords = [
            {"type": "IfStatement", "marker": "q2a", "keyword": "if ( q2a", "part": "q2If"},
            {"type": "WhileStatement", "marker": "q2w", "keyword": "while ( q2w", "part": "q2While"},
            {"type": "ForStatement", "marker": "q2i", "keyword": "for ( q2i", "part": "q2For"},
            {"type": "SwitchStatement", "marker": "q4s", "keyword": "switch ( q4s", "part": "q2Switch"}
        ];
        var states = [];
        var evidence = [];
        for (var k in keywords) {
            var node = statementOf(k.type, k.marker);
            var at = offsetOf(k.keyword);
            var start = !isStruct(node) ? -1 : position(node, "start");
            var state = "unknown";
            if (start >= 0) {
                state = start > at ? "true" : (start == at ? "false" : "unknown"); // before the keyword is not a quirk of this kind: the probe cannot tell
            }
            arguments.found.parts[k.part] = state;
            arrayAppend(states, state);
            arrayAppend(evidence, k.part & " " & describe(!isStruct(node) ? "" : node) & " (keyword at " & at & ")");
        }
        // an `if` also ends after the blank lines and comments that follow it
        var ifNode = statementOf("IfStatement", "q2a");
        var closing = find("}", variables.source, offsetOf("q2x = 1;") + 1) - 1;
        var end = !isStruct(ifNode) ? -1 : position(ifNode, "end");
        arguments.found.parts["q2IfEnd"] = end < 0 ? "unknown" : (end > closing + 1 ? "true" : (end == closing + 1 ? "false" : "unknown"));
        arrayAppend(evidence, "q2IfEnd closing brace ends at " & (closing + 1));
        note(arguments.found, "q2", combine(states), arrayToList(evidence, "; "));
    }

    private void function q3(required struct found) {
        var binary = statementOf("BinaryExpression", "q3i");
        var ident = identifier("q3i");
        var left = get(binary, "left"); // the postfix update: an UpdateExpression (7.1, 8.0), a UnaryExpression (7.0): its type is not read
        var identStart = position(ident, "start");
        var leftStart = position(left, "start");
        var binStart = position(binary, "start");
        var state = "unknown";
        if (identStart >= 0 && leftStart >= 0) {
            state = leftStart > identStart ? "true" : (leftStart == identStart ? "false" : "unknown");
        }
        arguments.found.parts["q3Binary"] = identStart < 0 || binStart < 0 ? "unknown" : (binStart > identStart ? "true" : (binStart == identStart ? "false" : "unknown"));
        note(arguments.found, "q3", state, "left of the comparison " & describe(left) & ", the variable " & describe(ident) & ", BinaryExpression " & describe(binary));
    }

    private void function q4(required struct found) {
        var checks = {};
        checks.q4Null = assigned("q4a");
        checks.q4Callee = calleeOf("q4b");
        var guarded = statementOf("IfStatement", "q2a");
        checks.q4Block = isStruct(guarded) ? (get(guarded, "consequent")) : "";
        var outer = statementOf("IfStatement", "q4c");
        checks.q4ElseIf = !isStruct(outer) ? "" : (get(outer, "alternate"));
        var switched = statementOf("SwitchStatement", "q4s");
        checks.q4SwitchCase = !isStruct(switched) ? "" : firstOf(switched, "SwitchCase");
        var object = assigned("q4o");
        checks.q4Property = !isStruct(object) ? "" : firstOf(object, "Property"); // a call with named arguments on Lucee 7.0
        if (isStruct(object) && !isStruct(checks.q4Property)) {
            checks.q4Property = firstOf(object, "NamedArgument");
        }
        var states = [];
        var evidence = [];
        // a node "has no position" when it has no start (a node with a start only is a finding of q4 too, in the evidence)
        for (var part in ["q4Null", "q4Callee", "q4Block", "q4ElseIf", "q4SwitchCase", "q4Property"]) {
            var node = structKeyExists(checks, part) ? checks[part] : "";
            var state = !isStruct(node) ? "unknown" : (position(node, "start") < 0 ? "true" : "false");
            arguments.found.parts[part] = state;
            arrayAppend(states, state);
            arrayAppend(evidence, part & " " & describe(!isStruct(node) ? "" : node));
        }
        note(arguments.found, "q4", combine(states), arrayToList(evidence, "; "));
    }

    private void function q5(required struct found) {
        var states = [];
        var evidence = [];
        var created = assigned("q5a");
        var at = offsetOf("new q5X()");
        var end = !isStruct(created) ? -1 : position(created, "end");
        var state = end < 0 || position(created, "start") < 0 ? "unknown" : (end < at + len("new q5X()") ? "true" : "false");
        arguments.found.parts["q5New"] = state;
        arrayAppend(states, state);
        arrayAppend(evidence, "q5New " & describe(!isStruct(created) ? "" : created) & " (the expression is " & at & "-" & (at + len("new q5X()")) & ")");
        var closure = assigned("q5b");
        var keyword = offsetOf("function() { return 1; }");
        var start = !isStruct(closure) ? -1 : position(closure, "start");
        state = start < 0 ? "unknown" : (start > keyword ? "true" : (start == keyword ? "false" : "unknown"));
        arguments.found.parts["q5Closure"] = state;
        arrayAppend(states, state);
        arrayAppend(evidence, "q5Closure " & describe(!isStruct(closure) ? "" : closure) & " (the keyword is at " & keyword & ")");
        note(arguments.found, "q5", combine(states), arrayToList(evidence, "; "));
    }

    private void function q6(required struct found) {
        var states = [];
        var evidence = [];
        for (var part in [{"name": "q6Chain", "node": assigned("q6a"), "text": "q6o.q6p.q6q"}, {"name": "q6Call", "node": assigned("q6b"), "text": "q6o.q6m( 1 )"}]) {
            var slice = sliceOf(part.node);
            var state = "unknown";
            if (hasSlice(part.node)) {
                var covered = trim(slice);
                state = compare(covered, part.text) == 0 ? "false" : (len(covered) < len(part.text) && compare(left(part.text, len(covered)), covered) == 0 ? "true" : "unknown");
            }
            arguments.found.parts[part.name] = state;
            arrayAppend(states, state);
            arrayAppend(evidence, part.name & " " & describe(!isStruct(part.node) ? "" : part.node));
        }
        note(arguments.found, "q6", combine(states), arrayToList(evidence, "; "));
    }

    private void function q7(required struct found) {
        var first = baseOf(identifier("q7a"));
        var later = baseOf(identifier("q7b"));
        var state = "unknown";
        if (listFind("0,1", first) && listFind("0,1", later)) {
            state = first != later ? "true" : "false";
        }
        note(arguments.found, "q7", state, "q7a (line 1) column base " & first & ", q7b (a later line) column base " & later);
    }

    /** q8: a call that ends in `)` takes the blanks before the `;` (`q8f( 1 ) ;`) */
    private void function q8(required struct found) {
        var call = assigned("q8a");
        var text = sliceOf(call);
        if (!hasSlice(call) || compare(rtrim(text), "q8f( 1 )") != 0) {
            note(arguments.found, "q8", "unknown", describe(call));
            return;
        }
        note(arguments.found, "q8", compare(text, rtrim(text)) != 0 ? "true" : "false", describe(call));
    }

    /** q9: a do/while has no start (it has an end, which is before the closing parenthesis or not: in the evidence) */
    private void function q9(required struct found) {
        var node = statementOf("DoWhileStatement", "q9w");
        var start = position(node, "start");
        var end = position(node, "end");
        var paren = find(")", variables.source, offsetOf("while ( q9w") + 1) - 1;
        arguments.found.parts["q9End"] = end < 0 ? "none" : (end < paren ? "before-paren" : (end == paren ? "at-paren" : "after-paren"));
        note(arguments.found, "q9", !isStruct(node) ? "unknown" : (start < 0 ? "true" : "false"), describe(node) & " (the closing parenthesis is at " & paren & ")");
    }

    /** q10: the parts of a `var` declaration have no position (the member expression itself, its scope and its name are three findings) */
    private void function q10(required struct found) {
        var member = memberOf("q10v");
        var states = [];
        var shown = [];
        for (var part in [{"name": "q10Member", "node": member}, {"name": "q10Object", "node": get(member, "object")}, {"name": "q10Property", "node": get(member, "property")}]) {
            var state = !isStruct(part.node) ? "unknown" : (position(part.node, "start") < 0 ? "true" : "false");
            arguments.found.parts[part.name] = state;
            arrayAppend(states, state);
            arrayAppend(shown, part.name & " " & describe(part.node));
        }
        note(arguments.found, "q10", combine(states), arrayToList(shown, "; "));
    }

    /** the base of the column of a node: its column minus where it is on its line (0 when the columns count from 0, 1 from 1), -1 when it cannot be said */
    private numeric function baseOf(any node) {
        if (!isStruct(arguments.node) || !structKeyExists(arguments.node, "start") || !isStruct(arguments.node.start)) {
            return -1;
        }
        var start = arguments.node.start;
        if (!structKeyExists(start, "line") || !structKeyExists(start, "column") || !structKeyExists(start, "offset") || !isNumeric(start.line) || start.line < 1) {
            return -1;
        }
        var lineStart = 0;
        for (var i = 1; i < start.line; i++) {
            var newline = find(chr(10), variables.source, lineStart + 1);
            if (newline == 0) {
                return -1;
            }
            lineStart = newline;
        }
        return start.column - (start.offset - lineStart);
    }

    // ---- finding the nodes

    /** the nodes of the tree, in pre-order, each with its parent and its depth */
    private void function collect(any node, any parent, numeric depth) {
        if (isStruct(arguments.node)) {
            if (isSimpleValue(get(arguments.node, "type")) && len(get(arguments.node, "type"))) {
                arrayAppend(variables.nodes, {"node": arguments.node, "parent": arguments.parent, "depth": arguments.depth});
            }
            var owner = isSimpleValue(get(arguments.node, "type")) && len(get(arguments.node, "type")) ? arguments.node : arguments.parent;
            for (var key in arguments.node) {
                if (structKeyExists(arguments.node, key) && (isStruct(arguments.node[key]) || isArray(arguments.node[key]))) {
                    collect(arguments.node[key], owner, arguments.depth + 1);
                }
            }
        } else if (isArray(arguments.node)) {
            for (var item in arguments.node) {
                if (isStruct(item) || isArray(item)) {
                    collect(item, arguments.parent, arguments.depth);
                }
            }
        }
    }

    /** a key of a node, "" when the node is not a struct or the key is not there (or holds nothing) */
    private any function get(any node, required string key) {
        return isStruct(arguments.node) && structKeyExists(arguments.node, arguments.key) ? arguments.node[arguments.key] : "";
    }

    private string function typeOf(any node) {
        var type = get(arguments.node, "type");
        return isSimpleValue(type) ? type : "";
    }

    private string function name(any node) {
        var name = get(arguments.node, "name");
        return isSimpleValue(name) ? name : "";
    }

    private any function identifier(required string marker) {
        for (var item in variables.nodes) {
            if (isNamed(item.node, arguments.marker)) {
                return item.node;
            }
        }
        return "";
    }

    /**
     * Whether a node is the variable written as marker: an Identifier that has the name (astFromPath), or, where the tree carries no names (the
     * compiler's: a variable is a MemberExpression with a position only), an Identifier or MemberExpression that starts where the marker is in the text
     * and begins with it. The first spelling of a marker in the probe is the variable.
     */
    private boolean function isNamed(any node, required string marker) {
        var type = typeOf(arguments.node);
        if (type == "Identifier" && name(arguments.node) == arguments.marker) {
            return true;
        }
        if ((type == "Identifier" || type == "MemberExpression") && hasSlice(arguments.node) && position(arguments.node, "start") == offsetOf(arguments.marker)) {
            return compareNoCase(left(sliceOf(arguments.node), len(arguments.marker)), arguments.marker) == 0;
        }
        return false;
    }

    /** the right side of the assignment `marker = ...` */
    private any function assigned(required string marker) {
        for (var item in variables.nodes) {
            if (typeOf(item.node) == "AssignmentExpression" && isNamed(get(item.node, "left"), arguments.marker) && isStruct(get(item.node, "right"))) {
                return item.node.right;
            }
        }
        return "";
    }

    /** the call `marker( ... )` as an expression statement: its callee */
    private any function calleeOf(required string marker) {
        for (var item in variables.nodes) {
            if (typeOf(item.node) == "CallExpression" && isStruct(get(item.node, "callee")) && name(item.node.callee) == arguments.marker) {
                return item.node.callee;
            }
        }
        return "";
    }

    /** the member expression `var marker`: its property is the marker */
    private any function memberOf(required string marker) {
        for (var item in variables.nodes) {
            if (typeOf(item.node) == "MemberExpression" && ((isStruct(get(item.node, "property")) && name(item.node.property) == arguments.marker) || (hasSlice(item.node) && compareNoCase(left(sliceOf(item.node), len("var " & arguments.marker)), "var " & arguments.marker) == 0))) {
                return item.node;
            }
        }
        return "";
    }

    /** the innermost statement of a type that holds an identifier named marker */
    private any function statementOf(required string type, required string marker) {
        var best = {"depth": -1};
        for (var item in variables.nodes) {
            if (typeOf(item.node) == arguments.type && item.depth > best.depth && holds(item.node, arguments.marker)) {
                best = item;
            }
        }
        return structKeyExists(best, "node") ? best.node : "";
    }

    private boolean function holds(any node, required string marker) {
        if (isStruct(arguments.node)) {
            if (isNamed(arguments.node, arguments.marker)) {
                return true;
            }
            for (var key in arguments.node) {
                if (structKeyExists(arguments.node, key) && (isStruct(arguments.node[key]) || isArray(arguments.node[key])) && holds(arguments.node[key], arguments.marker)) {
                    return true;
                }
            }
        } else if (isArray(arguments.node)) {
            for (var item in arguments.node) {
                if ((isStruct(item) || isArray(item)) && holds(item, arguments.marker)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** the first node of a type under a node (the node's own descendants) */
    private any function firstOf(required struct under, required string type) {
        if (typeOf(arguments.under) == arguments.type) {
            return arguments.under;
        }
        for (var key in arguments.under) {
            if (structKeyExists(arguments.under, key)) {
                var child = arguments.under[key];
                var found = "";
                if (isStruct(child)) {
                    found = firstOf(child, arguments.type);
                } else if (isArray(child)) {
                    for (var item in child) {
                        if (isStruct(item)) {
                            found = firstOf(item, arguments.type);
                            if (isStruct(found)) {
                                break;
                            }
                        }
                    }
                }
                if (isStruct(found)) {
                    return found;
                }
            }
        }
        return "";
    }

    // ---- reading positions and text

    /** the 0-based offset of a spelling in the probe's text */
    private numeric function offsetOf(required string text) {
        return find(arguments.text, variables.source) - 1;
    }

    /** an offset of a node ("start" or "end"), -1 when it has none */
    private numeric function position(any node, required string which) {
        if (isStruct(arguments.node) && structKeyExists(arguments.node, arguments.which) && isStruct(arguments.node[arguments.which])
            && structKeyExists(arguments.node[arguments.which], "offset") && isNumeric(arguments.node[arguments.which].offset)) {
            return arguments.node[arguments.which].offset;
        }
        return -1;
    }

    private boolean function hasSlice(any node) {
        var s = position(arguments.node, "start");
        var e = position(arguments.node, "end");
        return s >= 0 && e >= s && e <= len(variables.source);
    }

    /** the text a node spans, "" when it has no start and end inside the source (see hasSlice) */
    private any function sliceOf(any node) {
        if (!hasSlice(arguments.node)) {
            return "";
        }
        var s = position(arguments.node, "start");
        var e = position(arguments.node, "end");
        if (s < 0 || e < s || e > len(variables.source)) {
            return "";
        }
        return mid(variables.source, s + 1, e - s);
    }

    /** "Type start-end [text]" for the evidence; blanks are shown as _ and newlines as \n */
    private string function describe(any node) {
        if (!isStruct(arguments.node)) {
            return "(no node)";
        }
        var s = position(arguments.node, "start");
        var e = position(arguments.node, "end");
        var text = (s >= 0 && e >= s && e <= len(variables.source)) ? " [" & replace(replace(mid(variables.source, s + 1, e - s), " ", "_", "all"), chr(10), "\n", "all") & "]" : "";
        return typeOf(arguments.node) & " " & (s >= 0 ? s : "-") & "-" & (e >= 0 ? e : "-") & text;
    }

    // ---- the answer

    private void function note(required struct found, required string quirk, required string state, required string evidence) {
        arguments.found[arguments.quirk] = arguments.state;
        arguments.found.evidence[arguments.quirk] = arguments.evidence;
    }

    /** one state out of the states of the parts: present when any is, absent when all are, unknown otherwise */
    private string function combine(required array states) {
        if (arrayFind(arguments.states, "true")) {
            return "true";
        }
        for (var state in arguments.states) {
            if (state != "false") {
                return "unknown";
            }
        }
        return "false";
    }
}
