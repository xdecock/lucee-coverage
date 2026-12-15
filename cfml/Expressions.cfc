/**
 * The branches inside an expression: the test of a ternary, each operand of AND / OR, the left side of an Elvis operator.
 * Lucee's execution log cannot see them (an expression is part of one statement), so the Java agent started with the
 * "expressions" argument counts the way each conditional jump of the compiled page goes (see Probes.java), and this
 * component says which jump is which, by compiling the AST in the head the way Lucee does:
 *
 *   V(x)  the jumps that compute the value of x      T(x)  the jumps that test x (V(x), then one to test the value)
 *   a comparison, AND, OR and NOT are computed as boolean values, then tested: V(cmp) = 1 + V(operands),
 *   V(AND/OR) = T(left) + T(right), V(NOT) = T(argument), V(a ? b : c) = T(a) + V(b) + V(c), V(a ?: b) = 1 + V(b)
 *   the test of an if / while / for is T(test)
 *
 * The number of jumps of a source line is checked against the jumps of the class: when they differ (a construct this does
 * not know adds some), the line is reported as not measurable and nothing is derived from it. See
 * experiments/expression-branches in the design repository for how the model was checked, on Lucee 5.3 to 8.0.
 */
component {

    variables.COMPARE = ["EQ", "NEQ", "LT", "LTE", "GT", "GTE", "LE", "GE", "EQV", "NEV", "CT", "NCT", "IS", "ISNOT", "LESS_THAN", "GREATER_THAN"];
    variables.statementLine = 0;
    variables.statementKey = "";
    variables.ranges = {};
    variables.statementCount = 0;

    /**
     * @return struct: events (struct "first:last line of a statement" -> array of the jumps expected in it, in code order:
     *         {role, kind, label, line, reportLine}; role is "skip" for a jump that is not a decision of the source)
     *         and ranges (array of {first, last}: the lines of every statement)
     */
    struct function find(required string path) {
        var events = [];
        variables.statementLine = 0;
        variables.statementKey = "";
        variables.statementCount = 0;
        variables.ranges = {};
        walk(astFromPath(arguments.path), events, false);
        // Statements are known by an id while walking; two with the same lines are one (a function and its statements on one line).
        var finalKey = {};
        var ranges = {};
        for (var id in variables.ranges) {
            var range = variables.ranges[id];
            finalKey[id] = range.first & ":" & range.last;
            ranges[finalKey[id]] = range;
        }
        var byStatement = {};
        for (var event in events) {
            var key = finalKey[event.statement];
            if (!structKeyExists(byStatement, key)) {
                byStatement[key] = [];
            }
            byStatement[key].append(event);
        }
        return {"events": byStatement, "ranges": ranges};
    }

    /**
     * Jumps are matched with the expectations of the statement they are in (the innermost statement whose lines contain the
     * jump's line): a statement spread over several lines has its jumps on lines of its own, not those of the expression.
     *
     * @expected result of find()
     * @jumps    Coverage.jumps(pageClass): maps with line, opcode, fall, taken, in code order
     * @return   struct: decisions (same shape as Branches.count()), unmeasured (array of {line, expected, actual})
     */
    struct function count(required struct expected, required array jumps) {
        // line -> the innermost statement that holds it: the one that starts last (a statement ends where the next one
        // starts, so two neighbours share a line, and the later one owns it), then the smallest
        var owner = {};
        var size = {};
        var started = {};
        for (var key in arguments.expected.ranges) {
            var range = arguments.expected.ranges[key];
            for (var line = range.first; line <= range.last; line++) {
                var l = toString(line);
                if (!structKeyExists(owner, l) || range.first > started[l] || (range.first == started[l] && range.last - range.first < size[l])) {
                    owner[l] = key;
                    started[l] = range.first;
                    size[l] = range.last - range.first;
                }
            }
        }
        var actual = {};
        for (var jump in arguments.jumps) {
            var l = toString(jump["line"]);
            if (!structKeyExists(owner, l)) {
                continue;
            }
            if (!structKeyExists(actual, owner[l])) {
                actual[owner[l]] = [];
            }
            actual[owner[l]].append(jump);
        }
        var decisions = [];
        var unmeasured = [];
        var keys = structKeyArray(arguments.expected.events);
        keys.sort(function(a, b) {
            return val(listFirst(a, ":")) - val(listFirst(b, ":"));
        });
        for (var key in keys) {
            var want = arguments.expected.events[key];
            var got = structKeyExists(actual, key) ? actual[key] : [];
            var decides = false;
            for (var event in want) {
                decides = decides || event.role != "skip";
            }
            if (!decides) {
                continue;
            }
            // A null literal is a jump only with full null support (a setting of the application, not visible from the source):
            // the statement matches with or without them
            if (arrayLen(want) != arrayLen(got)) {
                var withoutNull = [];
                for (var event in want) {
                    if (event.kind != "null") {
                        withoutNull.append(event);
                    }
                }
                if (arrayLen(withoutNull) == arrayLen(got)) {
                    want = withoutNull;
                }
            }
            if (arrayLen(want) != arrayLen(got)) {
                unmeasured.append({"line": val(listFirst(key, ":")), "expected": arrayLen(want), "actual": arrayLen(got)});
                continue;
            }
            var found = [];
            for (var i = 1; i <= arrayLen(want); i++) {
                if (want[i].role != "skip") {
                    var decision = decide(want[i], got[i], want[i].reportLine);
                    if (isNull(decision)) {
                        found = [];
                        unmeasured.append({"line": val(listFirst(key, ":")), "expected": arrayLen(want), "actual": arrayLen(got)});
                        break;
                    }
                    found.append(decision);
                }
            }
            decisions.append(found, true);
        }
        return {"decisions": decisions, "unmeasured": unmeasured};
    }

    // ---- the counts of a jump ----

    private any function decide(required struct event, required struct jump, required numeric line) {
        var opcode = arguments.jump["opcode"];
        var fall = arguments.jump["fall"];
        var taken = arguments.jump["taken"];
        var first = {};
        var second = {};
        if (arguments.event.role == "elvis") {
            // the left side was there (not null) or not: IFNULL jumps when it is null, IFNONNULL when it is not,
            // and Lucee 5.3 tests a boolean (IFEQ) that is false for "null": the fall-through is "there" for all three
            if (opcode == 198) {
                first = {"label": "left", "hits": fall};
                second = {"label": "right", "hits": taken};
            } else if (opcode == 199) {
                first = {"label": "left", "hits": taken};
                second = {"label": "right", "hits": fall};
            } else if (opcode == 153) {
                first = {"label": "left", "hits": fall};
                second = {"label": "right", "hits": taken};
            } else {
                return;
            }
        } else {
            // the value of a boolean was tested: IFEQ jumps when it is false, IFNE when it is true
            var whenTrue = opcode == 153 ? fall : taken;
            var whenFalse = opcode == 153 ? taken : fall;
            if (opcode != 153 && opcode != 154) {
                return;
            }
            if (arguments.event.role == "ternary") {
                first = {"label": "then", "hits": whenTrue};
                second = {"label": "else", "hits": whenFalse};
            } else {
                first = {"label": arguments.event.label & " true", "hits": whenTrue};
                second = {"label": arguments.event.label & " false", "hits": whenFalse};
            }
        }
        var arms = [first, second];
        var covered = 0;
        for (var arm in arms) {
            arm["measurable"] = true;
            arm["exact"] = true;
            covered += arm.hits > 0 ? 1 : 0;
        }
        return {"kind": arguments.event.kind, "line": arguments.line, "reached": fall + taken, "arms": arms, "covered": covered, "total": 2};
    }

    // ---- compiling the AST in the head ----

    private string function typeOf(any node) {
        return isStruct(arguments.node) && has(arguments.node, "type") && isSimpleValue(arguments.node.type) ? arguments.node.type : "";
    }

    private boolean function has(required struct node, required string key) {
        return structKeyExists(arguments.node, arguments.key) && !isNull(arguments.node[arguments.key]);
    }

    private numeric function lineOf(any node) {
        if (isStruct(arguments.node) && has(arguments.node, "start") && has(arguments.node.start, "line")) {
            return arguments.node.start.line;
        }
        return 0;
    }

    private struct function event(required string role, required string kind, required any node, string label = "") {
        var line = lineOf(arguments.node);
        return {
            "role": arguments.role, "kind": arguments.kind, "line": line, "label": arguments.label,
            "reportLine": variables.statementLine > 0 ? variables.statementLine : line, "statement": variables.statementKey
        };
    }

    // The children of a node in the order the code runs them: lists keep theirs, the others are put in source order. "listed"
    // is true for the elements of a body: they are the statements, whatever their type.
    private array function children(required struct node) {
        var found = [];
        for (var key in arguments.node) {
            if (key == "start" || key == "end" || key == "type" || !has(arguments.node, key)) {
                continue;
            }
            var value = arguments.node[key];
            if (isArray(value)) {
                for (var item in value) {
                    if (isStruct(item) || isArray(item)) {
                        found.append({"node": item, "listed": key == "body"});
                    }
                }
            } else if (isStruct(value)) {
                found.append({"node": value, "listed": false});
            }
        }
        found.sort(function(a, b) {
            var oa = isStruct(a.node) && has(a.node, "start") && has(a.node.start, "offset") ? a.node.start.offset : -1;
            var ob = isStruct(b.node) && has(b.node, "start") && has(b.node.start, "offset") ? b.node.start.offset : -1;
            return oa == -1 || ob == -1 ? 0 : oa - ob;
        });
        return found;
    }

    // The jumps of the statements and expressions below a node, whatever they are. The line a branch is reported on is the
    // one of the statement it is in (Cobertura has no line for the rest of a multi-line statement), the line it is matched
    // on is the one of its own construct.
    private void function walk(any node, required array events, required boolean skip, boolean listed = false) {
        var state = enter(arguments.node, arguments.listed);
        try {
            visit(arguments.node, arguments.events, arguments.skip);
        } finally {
            leave(state);
        }
    }

    // Starts a statement when the node is one (see walk()); returns what leave() needs.
    private struct function enter(any node, required boolean listed) {
        var state = {"outer": variables.statementLine, "outerKey": variables.statementKey, "statement": false};
        var type = typeOf(arguments.node);
        // The text between the tags of a template is a statement that outputs a string literal: no jump is in it, and its
        // lines would otherwise take the jumps of the tag next to it.
        var text = type == "ExpressionStatement" && isStruct(arguments.node) && has(arguments.node, "expression") && typeOf(arguments.node.expression) == "StringLiteral";
        // The position of a statement is its own, or the one of its expression when the statement has none (a var x = ... ;).
        var bounds = arguments.node;
        if (type == "ExpressionStatement" && !has(arguments.node, "start") && has(arguments.node, "expression") && isStruct(arguments.node.expression)) {
            bounds = arguments.node.expression;
        }
        state.statement = (arguments.listed || reFind("(Statement|Declaration)$", type) || type == "CFMLTag") && !text && lineOf(bounds) > 0;
        if (state.statement) {
            // Where it ends is found while walking, from what is in it: the end of a statement is where the next one
            // starts, and the end of a call stops at its callee.
            variables.statementCount++;
            variables.statementKey = "s" & variables.statementCount;
            variables.statementLine = lineOf(bounds);
            variables.ranges[variables.statementKey] = {"first": variables.statementLine, "last": variables.statementLine};
        }
        if (!text) {
            widen(arguments.node);
        }
        return state;
    }

    private void function leave(required struct state) {
        if (arguments.state.statement && arguments.state.outerKey != "") {
            variables.ranges[arguments.state.outerKey].last = max(variables.ranges[arguments.state.outerKey].last, variables.ranges[variables.statementKey].last);
        }
        variables.statementLine = arguments.state.outer;
        variables.statementKey = arguments.state.outerKey;
    }

    // The statement being walked reaches at least the last line of what is in it.
    private void function widen(any node) {
        if (variables.statementKey == "" || !isStruct(arguments.node) || !has(arguments.node, "end") || !has(arguments.node.end, "line")) {
            return;
        }
        var last = arguments.node.end.line;
        // a tag ends where the next line starts: that line is not part of it
        if (has(arguments.node.end, "column") && arguments.node.end.column <= 1 && has(arguments.node, "start") && last > arguments.node.start.line) {
            last--;
        }
        variables.ranges[variables.statementKey].last = max(variables.ranges[variables.statementKey].last, last);
    }

    private void function visit(any node, required array events, required boolean skip) {
        if (isArray(arguments.node)) {
            for (var item in arguments.node) {
                walk(item, arguments.events, arguments.skip);
            }
            return;
        }
        if (!isStruct(arguments.node)) {
            return;
        }
        var type = typeOf(arguments.node);
        var op = has(arguments.node, "operator") && isSimpleValue(arguments.node.operator) ? arguments.node.operator : "";
        switch (type) {
            case "CastExpression":
                walk(arguments.node.argument, arguments.events, arguments.skip);
                return;
            case "NullLiteral":
                // Lucee tests the null it pushes: one jump that is not a decision
                arguments.events.append(event("skip", "null", arguments.node));
                return;
            case "BinaryExpression":
                if (op == "AND" || op == "OR") {
                    var kind = op == "AND" ? "and" : "or";
                    test(arguments.node.left, arguments.events, arguments.skip ? "skip" : "operand", kind, "left", arguments.skip);
                    test(arguments.node.right, arguments.events, arguments.skip ? "skip" : "operand", kind, "right", arguments.skip);
                    return;
                }
                if (op == "ELVIS") {
                    arguments.events.append(event(arguments.skip ? "skip" : "elvis", "elvis", arguments.node));
                    walk(arguments.node.right, arguments.events, arguments.skip);
                    return;
                }
                if (arrayFindNoCase(variables.COMPARE, op)) {
                    walk(arguments.node.left, arguments.events, arguments.skip);
                    walk(arguments.node.right, arguments.events, arguments.skip);
                    arguments.events.append(event("skip", "compare", arguments.node));
                    return;
                }
                break;
            case "UnaryExpression":
                if (op == "NOT") {
                    test(arguments.node.argument, arguments.events, "skip", "not", "", arguments.skip);
                    return;
                }
                break;
            case "ConditionalExpression":
                test(arguments.node.test, arguments.events, arguments.skip ? "skip" : "ternary", "ternary", "", arguments.skip);
                walk(arguments.node.consequent, arguments.events, arguments.skip);
                walk(arguments.node.alternate, arguments.events, arguments.skip);
                return;
            case "IfStatement": case "WhileStatement": case "DoWhileStatement": case "ForStatement":
                // The decision of an if / while / for is counted from the statements (Branches.cfc): its test jump is not one.
                // The header of a for is compiled in an order that is not the one of the source: its jumps are counted, not used.
                var inFor = type == "ForStatement";
                for (var child in orderedKeys(arguments.node)) {
                    if (child == "test") {
                        // An else if has no position, but its test has: the jumps of the test are on the line of the else if,
                        // not in the lines of the statement it is nested in.
                        var chained = type == "IfStatement" && !has(arguments.node, "start");
                        var state = chained ? enter(arguments.node.test, true) : {};
                        test(arguments.node.test, arguments.events, "skip", "test", "", arguments.skip || inFor);
                        if (chained) {
                            leave(state);
                        }
                    } else if (has(arguments.node, child)) {
                        walk(arguments.node[child], arguments.events, arguments.skip || (inFor && child != "body"));
                    }
                }
                return;
            case "CFMLTag":
                if ((arguments.node.isBuiltIn ?: false) && listFindNoCase("if,elseif", arguments.node.name)) {
                    for (var attribute in arguments.node.attributes ?: []) {
                        test(attribute.value, arguments.events, "skip", "test", "", arguments.skip);
                    }
                    walk(arguments.node.body ?: [], arguments.events, arguments.skip);
                    return;
                }
                break;
        }
        for (var child in children(arguments.node)) {
            walk(child.node, arguments.events, arguments.skip, child.listed);
        }
    }

    // test(x): the jumps that compute x, then the one that tests its value; that one is the decision of the consumer
    private void function test(any node, required array events, required string role, required string kind, required string label, required boolean skip) {
        walk(arguments.node, arguments.events, arguments.skip);
        arguments.events.append(event(arguments.role, arguments.kind, isStruct(arguments.node) ? arguments.node : {}, arguments.label));
    }

    private array function orderedKeys(required struct node) {
        var keys = ["test", "init", "update", "consequent", "alternate", "body"];
        var extra = [];
        for (var key in arguments.node) {
            if (key != "start" && key != "end" && key != "type" && !arrayFindNoCase(keys, key)) {
                extra.append(key);
            }
        }
        return keys.append(extra, true);
    }

}
