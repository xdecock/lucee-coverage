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
    variables.TESTED_LOOPS = ["IfStatement", "WhileStatement", "DoWhileStatement"];

    /**
     * @return struct line -> array of the jumps expected on that line, in code order: {role, kind, label}.
     *         role is "skip" for a jump that is not a decision of the source.
     */
    struct function find(required string path) {
        var events = [];
        walk(astFromPath(arguments.path), events, false);
        var byLine = {};
        for (var event in events) {
            var key = toString(event.line);
            if (!structKeyExists(byLine, key)) {
                byLine[key] = [];
            }
            byLine[key].append(event);
        }
        return byLine;
    }

    /**
     * @expected result of find()
     * @jumps    Coverage.jumps(pageClass): maps with line, opcode, fall, taken, in code order
     * @return   struct: decisions (same shape as Branches.count()), unmeasured (array of {line, expected, actual})
     */
    struct function count(required struct expected, required array jumps) {
        var actual = {};
        for (var jump in arguments.jumps) {
            var key = toString(jump["line"]);
            if (!structKeyExists(actual, key)) {
                actual[key] = [];
            }
            actual[key].append(jump);
        }
        var decisions = [];
        var unmeasured = [];
        var lines = {};
        structAppend(lines, arguments.expected);
        structAppend(lines, actual, false);
        var keys = structKeyArray(lines);
        arraySort(keys, "numeric");
        for (var key in keys) {
            var want = structKeyExists(arguments.expected, key) ? arguments.expected[key] : [];
            var got = structKeyExists(actual, key) ? actual[key] : [];
            var decides = false;
            for (var event in want) {
                decides = decides || event.role != "skip";
            }
            if (!decides && arrayLen(got) == arrayLen(want)) {
                continue;
            }
            if (arrayLen(want) != arrayLen(got)) {
                // Lines that only hold constructs Lucee compiles with jumps of its own are not worth a note.
                if (decides) {
                    unmeasured.append({"line": val(key), "expected": arrayLen(want), "actual": arrayLen(got)});
                }
                continue;
            }
            for (var i = 1; i <= arrayLen(want); i++) {
                if (want[i].role == "skip") {
                    continue;
                }
                var decision = decide(want[i], got[i], val(key));
                if (!isNull(decision)) {
                    decisions.append(decision);
                } else {
                    unmeasured.append({"line": val(key), "expected": arrayLen(want), "actual": arrayLen(got)});
                }
            }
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
        return {"role": arguments.role, "kind": arguments.kind, "line": lineOf(arguments.node), "label": arguments.label};
    }

    // The children of a node in the order the code runs them: lists keep theirs, the others are put in source order.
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
                        found.append(item);
                    }
                }
            } else if (isStruct(value)) {
                found.append(value);
            }
        }
        found.sort(function(a, b) {
            var oa = isStruct(a) && has(a, "start") && has(a.start, "offset") ? a.start.offset : -1;
            var ob = isStruct(b) && has(b, "start") && has(b.start, "offset") ? b.start.offset : -1;
            return oa == -1 || ob == -1 ? 0 : oa - ob;
        });
        return found;
    }

    // The jumps of the statements and expressions below a node, whatever they are.
    private void function walk(any node, required array events, required boolean skip) {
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
                        test(arguments.node.test, arguments.events, "skip", "test", "", arguments.skip || inFor);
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
            walk(child, arguments.events, arguments.skip);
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
