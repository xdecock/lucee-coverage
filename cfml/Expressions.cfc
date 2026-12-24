/**
 * The branches inside an expression: the test of a ternary, each operand of AND / OR, the left side of an Elvis operator.
 * Lucee's execution log cannot see them (an expression is part of one statement), so the Java agent started with the
 * "expressions" argument counts the way each conditional jump of the compiled page goes (see Probes.java), and this
 * component says which jump is which, by compiling the AST in the head the way Lucee does:
 *
 *   V(x)  the jumps that compute the value of x      T(x)  the jumps that test x (V(x), then one to test the value)
 *   a comparison, AND, OR and NOT are computed as boolean values, then tested: V(cmp) = 1 + V(operands),
 *   V(AND/OR) = T(left) + T(right), V(NOT) = T(argument), V(a ? b : c) = T(a) + V(b) + V(c), V(a ?: b) = V(a) + 1 + V(b)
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
    variables.tryDepth = 0;
    variables.hoisted = 0;
    variables.noise = [];
    variables.spans = "";
    variables.extents = createObject("java", "java.util.IdentityHashMap").init();
    variables.sourcePath = "";

    /**
     * The state of a parse lives in this component: use one instance per thread (the preparation thread of Coverage has its own).
     *
     * @ast the parse of the file when the caller has it already (shared with Decisions.find()); parsed here when not given
     * @return struct: events (struct "first:last line of a statement" -> array of the jumps expected in it, in code order:
     *         {role, kind, label, line, reportLine, parts}; role is "skip" for a jump that is not a decision of the source,
     *         parts for a decision: the ranges of source it tells about, see spanOf())
     *         and ranges (array of {first, last}: the lines of every statement)
     */
    struct function find(required string path, any ast) {
        var events = [];
        variables.statementLine = 0;
        variables.statementKey = "";
        variables.statementCount = 0;
        variables.tryDepth = 0;
        variables.hoisted = 0;
        variables.noise = [];
        variables.ranges = {};
        variables.spans = "";
        variables.extents = createObject("java", "java.util.IdentityHashMap").init();
        variables.sourcePath = arguments.path;
        variables.elseIf = new ElseIf(arguments.path);
        variables.chains = new ChainLimit();
        var tree = isNull(arguments.ast) ? astFromPath(arguments.path) : arguments.ast;
        variables.chains.apply(tree);
        walk(tree, events, false);
        // Statements are known by an id while walking; two with the same lines are one (a function and its statements on one line).
        var finalKey = {};
        var ranges = {};
        for (var id in variables.ranges) {
            var range = variables.ranges[id];
            finalKey[id] = range.first & ":" & range.last;
            ranges[finalKey[id]] = range;
        }
        // The jumps of a ?: that Lucee compiles in a method of its own (see steps()) come after all those of the statement, the try's
        // included, one method after the other: the outer ?: of two nested ones first.
        var hoisted = {};
        // Lucee 5 compiles them where they stand: count() takes the order of the code, unless the jumps are from such a method.
        var byStatement = {};
        var inline = {};
        // The jumps Lucee adds around a try are at lines: the statement that has the line gets them (the same rule that gives it
        // the jumps of the page, so that both agree whatever the lines of a statement are), where the try is in the order of the
        // code: after the events recorded before them, before those of what follows on the same line.
        var owner = ownersOf(ranges);
        var next = 1;
        for (var index = 1; index <= arrayLen(events) + 1; index++) {
            while (next <= arrayLen(variables.noise) && variables.noise[next].after < index) {
                var noise = variables.noise[next++];
                var line = toString(noise.line);
                if (!structKeyExists(owner, line)) {
                    continue;
                }
                if (!structKeyExists(byStatement, owner[line])) {
                    byStatement[owner[line]] = [];
                    inline[owner[line]] = [];
                }
                for (var n = 1; n <= noise.count; n++) {
                    var around = {"role": "skip", "kind": "try", "label": "", "line": noise.line, "reportLine": noise.line, "statement": owner[line]};
                    byStatement[owner[line]].append(around);
                    inline[owner[line]].append(around);
                }
            }
            if (index > arrayLen(events)) {
                break;
            }
            var event = events[index];
            var key = finalKey[event.statement];
            if (!structKeyExists(byStatement, key)) {
                byStatement[key] = [];
                inline[key] = [];
            }
            inline[key].append(event);
            if (structKeyExists(event, "method")) {
                if (!structKeyExists(hoisted, key)) {
                    hoisted[key] = {};
                }
                if (!structKeyExists(hoisted[key], event.method)) {
                    hoisted[key][event.method] = [];
                }
                hoisted[key][event.method].append(event);
            } else {
                byStatement[key].append(event);
            }
        }
        for (var key in hoisted) {
            var methods = structKeyArray(hoisted[key]);
            methods.sort("numeric");
            for (var method in methods) {
                byStatement[key].append(hoisted[key][method], true);
            }
        }
        for (var key in byStatement) {
            if (!structKeyExists(hoisted, key)) {
                structDelete(inline, key);
            }
        }
        return {"events": byStatement, "inline": inline, "ranges": ranges};
    }

    // line -> the innermost statement that holds it: the one that starts last (a statement ends where the next one
    // starts, so two neighbours share a line, and the later one owns it), then the smallest.
    // One sweep over the lines with a stack of the ranges that have started: ranges are pushed by their first line (the
    // smallest of equal starts last, so it is on top), and the top, once the ranges that ended are taken off, is the owner.
    // That is the range that started last, whatever buried it: the cost is that of sorting the ranges plus one step a line,
    // where giving every range its lines one by one costs the lines of every statement that holds others, so it grows with the nesting.
    // With the events of the statements: a line that a statement holds jumps on (its own construct is on it) is owned by the innermost one
    // that does, not by a statement that starts on the same line and has none (the return of `if ( a && b ) { return x; }`).
    private struct function ownersOf(required struct ranges, struct events = {}) {
        var owner = {};
        var all = arguments.ranges;
        var keys = structKeyArray(all);
        if (!arrayLen(keys)) {
            return owner;
        }
        keys.sort(function(a, b) {
            var ra = all[a];
            var rb = all[b];
            return ra.first != rb.first ? ra.first - rb.first : (rb.last - rb.first) - (ra.last - ra.first);
        });
        var stack = [];
        var next = 1;
        var last = 0;
        for (var key in keys) {
            last = max(last, all[key].last);
        }
        for (var line = all[keys[1]].first; line <= last; line++) {
            while (next <= arrayLen(keys) && all[keys[next]].first <= line) {
                stack.append(keys[next]);
                next++;
            }
            while (arrayLen(stack) && all[stack[arrayLen(stack)]].last < line) {
                arrayDeleteAt(stack, arrayLen(stack));
            }
            if (arrayLen(stack)) {
                var chosen = stack[arrayLen(stack)];
                for (var i = arrayLen(stack); i >= 1; i--) {
                    if (structKeyExists(arguments.events, stack[i]) && arguments.events[stack[i]].some(function(e) { return e.line == line; })) {
                        chosen = stack[i];
                        break;
                    }
                }
                owner[toString(line)] = chosen;
            }
        }
        return owner;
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
        var owner = ownersOf(arguments.expected.ranges, arguments.expected.events);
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
        var tooLong = []; // the lines where an expression over the limit (ChainLimit) starts
        for (var key in keys) {
            for (var event in arguments.expected.events[key]) {
                if (event.role == "too-long") {
                    tooLong.append(event.line);
                }
            }
        }
        for (var key in keys) {
            var want = arguments.expected.events[key];
            var got = structKeyExists(actual, key) ? actual[key] : [];
            // Lucee 6.0 and later names the method of such a ?: el…: without one, the jumps are in the order of the code
            if (structKeyExists(arguments.expected.inline, key) && !got.some(function(jump) { return left(jump["method"] ?: "", 2) == "el"; })) {
                want = arguments.expected.inline[key];
            }
            var decides = false;
            for (var event in want) {
                decides = decides || event.role != "skip";
            }
            if (!decides) {
                continue;
            }
            if (want.some(function(e) { return e.role == "too-long"; })) {
                unmeasured.append({"line": val(listFirst(key, ":")), "expected": arrayLen(want), "actual": arrayLen(got), "reason": "expression-too-long"});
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
                var left = {"line": val(listFirst(key, ":")), "expected": arrayLen(want), "actual": arrayLen(got)};
                // a statement on the lines of an expression over the limit can have been given its jumps
                var range = arguments.expected.ranges[key];
                if (tooLong.some(function(line) { return line >= range.first && line <= range.last; })) {
                    left["reason"] = "expression-too-long";
                }
                unmeasured.append(left);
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

    // a ternary whose alternate is the consequent: the same position (it cannot be for two nodes of a source), see LDEV-5977
    private boolean function duplicatedAlternate(required struct ternary) {
        var consequent = arguments.ternary.consequent ?: "";
        var alternate = arguments.ternary.alternate ?: "";
        if (!isStruct(consequent) || !isStruct(alternate) || !has(consequent, "start") || !has(alternate, "start")) {
            return false;
        }
        return has(consequent.start, "offset") && has(alternate.start, "offset") && consequent.start.offset == alternate.start.offset;
    }

    private any function decide(required struct event, required struct jump, required numeric line) {
        if (arguments.event.role == "poison") {
            return; // a jump that cannot be matched with the source: the statement is left out
        }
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
        // The parts of the source this decision tells about, with how often each was evaluated: an operand of && / ||, the two
        // results of a ternary, both sides of ?: . A part that could not be closed is not there (see Spans.cfc).
        var hits = {"reached": fall + taken, "first": first.hits, "second": second.hits};
        var spans = [];
        for (var part in arguments.event.parts ?: []) {
            if (!structIsEmpty(part.span)) {
                var span = {"from": part.span.from, "to": part.span.to, "hits": hits[part.hits]};
                // the arm this part is evaluated for: the then / else result of a ternary, the right side of ?: . The part that is tested
                // (an operand of && / ||, the left side of ?:) is evaluated whatever the outcome: it belongs to no arm, there is no key.
                if (part.hits == "first") {
                    span["arm"] = first.label;
                } else if (part.hits == "second") {
                    span["arm"] = second.label;
                }
                spans.append(span);
            }
        }
        var decision = {"kind": arguments.event.kind, "line": arguments.line, "reached": fall + taken, "arms": arms, "covered": covered, "total": 2};
        if (!structIsEmpty(arguments.event.condition ?: {})) {
            decision["condition"] = arguments.event.condition;
        }
        decision["spans"] = spans;
        return decision;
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

    // ---- where a decision is in the source ----

    // The parts of the source a decision tells about: [{hits: which count of the decision it is evaluated as, span}]. Only for a
    // jump that is a decision (role is not "skip"): the walk of a node and the text are not paid for the others.
    private array function partsOf(required array nodes, required array hits) {
        var parts = [];
        for (var i = 1; i <= arrayLen(arguments.nodes); i++) {
            parts.append({"hits": arguments.hits[i], "span": spanOf(arguments.nodes[i])});
        }
        // a ternary's two parts, or the two sides of ?: , that overlap are not told apart: neither is given
        if (arrayLen(parts) == 2 && !structIsEmpty(parts[1].span) && !structIsEmpty(parts[2].span) && before(parts[2].span.from, parts[1].span.to)) {
            parts[1].span = {};
            parts[2].span = {};
        }
        return parts;
    }

    // The range from the start of a to the end of b (two parts that follow each other), or {} when one is missing or they are not in order.
    private struct function joinSpans(required struct a, required struct b) {
        if (structIsEmpty(arguments.a) || structIsEmpty(arguments.b) || arguments.a.from.offset >= arguments.b.to.offset) {
            return {};
        }
        return {"from": arguments.a.from, "to": arguments.b.to};
    }

    private boolean function before(required struct a, required struct b) {
        return a.line < b.line || (a.line == b.line && a.column < b.column);
    }

    // Where a node is in the source: {from: {line, column}, to: {line, column}}, completed and trimmed from the text; empty
    // when nothing in it has a position or the range cannot be closed. The parser's own range can be short (a dotted name is
    // reported as its first word, a ternary starts at its consequent), so the range is the widest of the node and of everything under it.
    private struct function spanOf(any node) {
        var bounds = {"low": -1, "high": -1};
        extent(arguments.node, bounds);
        if (bounds.low < 0 || bounds.high <= bounds.low) {
            return {};
        }
        if (!isObject(variables.spans)) {
            // The parser's offsets do not count a byte order mark (its columns do not either), so the text is read without it.
            var source = charsetEncode(fileReadBinary(variables.sourcePath), "utf-8");
            variables.spans = new Spans(len(source) && asc(left(source, 1)) == 65279 ? mid(source, 2, len(source)) : source);
        }
        return variables.spans.close(bounds.low, bounds.high);
    }

    private void function extent(any node, required struct bounds) {
        if (!isNull(arguments.node)) {
            variables.chains.extent(arguments.node, arguments.bounds, variables.extents);
        }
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
            if (state.statement) {
                // Lucee runs the code that closes a try before a return, for each try the return is in
                if (typeOf(arguments.node) == "ReturnStatement") {
                    for (var depth = 1; depth <= variables.tryDepth; depth++) {
                        arguments.events.append(event("skip", "try", arguments.node));
                    }
                }
            }
        } finally {
            leave(state);
        }
    }

    // Starts a statement when the node is one (see walk()); returns what leave() needs.
    // line: the line the statement is reported on, when it is not the one of its position (an else if); 0 for that one
    private struct function enter(any node, required boolean listed, numeric line = 0) {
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
            variables.statementLine = arguments.line > 0 ? arguments.line : lineOf(bounds);
            variables.ranges[variables.statementKey] = {"first": variables.statementLine, "last": variables.statementLine};
        }
        if (!text) {
            widen(arguments.node);
        }
        return state;
    }

    // the line of the if of an else if (the test starts on the next line when the condition is on its own line)
    private numeric function elseIfLine(required any test) {
        if (!has(arguments.test, "start") || !has(arguments.test.start, "offset")) {
            return 0;
        }
        return variables.elseIf.line(arguments.test.start.offset, arguments.test.start.line);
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
        if (variables.chains.isOperator(arguments.node)) {
            operators(arguments.node, arguments.events, arguments.skip);
            return;
        }
        var type = typeOf(arguments.node);
        switch (type) {
            case "TryStatement":
                visitTry(arguments.node, arguments.events, arguments.skip);
                return;
            case "NullLiteral":
                // Lucee tests the null it pushes: one jump that is not a decision
                arguments.events.append(event("skip", "null", arguments.node));
                return;
            case "ChainTooLong":
                // how many jumps there are in it is not known: the statement is left out (see count())
                arguments.events.append(event("too-long", "too-long", arguments.node));
                return;
            case "IfStatement": case "WhileStatement": case "DoWhileStatement": case "ForStatement":
                // The decision of an if / while / for is counted from the statements (Branches.cfc): its test jump is not one.
                // The header of a for is compiled in an order that is not the one of the source: its jumps are counted, not used.
                var inFor = type == "ForStatement";
                for (var child in orderedKeys(arguments.node)) {
                    if (child == "test") {
                        // An else if has no position, but its test has: the jumps of the test are on the line of the else if,
                        // not in the lines of the statement it is nested in.
                        // The same for a do-while, which has no position at all: its test is on its own line, not on the one of the function.
                        var chained = (type == "IfStatement" || type == "DoWhileStatement") && !has(arguments.node, "start");
                        var state = chained ? enter(arguments.node.test, true, type == "IfStatement" ? elseIfLine(arguments.node.test) : 0) : {};
                        testNow(arguments.node.test, arguments.events, arguments.skip || inFor);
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
                        testNow(attribute.value, arguments.events, arguments.skip);
                    }
                    walk(arguments.node.body ?: [], arguments.events, arguments.skip);
                    return;
                }
                break;
        }
        // a function body is another method: the tries around the function are not around its returns
        var savedDepth = variables.tryDepth;
        if (reFind("^(Function|ArrowFunction|Closure|Lambda)", type)) {
            variables.tryDepth = 0;
        }
        // Lucee compiles nothing for what follows a return in the same block, so no jump is expected from it
        var dead = false;
        var around = loopJumps(arguments.node);
        var before = around.before;
        try {
            for (var child in children(arguments.node)) {
                if (typeOf(child.node) != "Attribute") {
                    while (before > 0) {
                        arguments.events.append(event("skip", "loop", arguments.node));
                        before--;
                    }
                }
                walk(child.node, dead && child.listed ? [] : arguments.events, arguments.skip, child.listed);
                dead = dead || (child.listed && typeOf(child.node) == "ReturnStatement");
            }
            var remaining = before + around.after;
            while (remaining > 0) {
                arguments.events.append(event("skip", "loop", arguments.node));
                remaining--;
            }
        } finally {
            variables.tryDepth = savedDepth;
        }
    }

    // The jumps of an expression and of the expressions under it, in code order. It does not recurse over them (a chain is as deep as it is long):
    // what is left to do is kept in a list. What is not an operator goes back to walk().
    private void function operators(required struct node, required array events, required boolean skip) {
        var todo = [];
        addSteps(todo, steps(arguments.node, arguments.skip));
        while (arrayLen(todo)) {
            var next = todo[arrayLen(todo)];
            arrayDeleteAt(todo, arrayLen(todo));
            if (structKeyExists(next, "mark")) {
                next.mark.at = arrayLen(arguments.events);
            } else if (structKeyExists(next, "open")) {
                next.open.at = arrayLen(arguments.events);
                next.open.method = ++variables.hoisted;
                next.open.statement = variables.statementKey;
            } else if (structKeyExists(next, "close")) {
                // what was added since, in this statement (not in a function written in the expression) and not in an inner method
                for (var i = next.close.at + 1; i <= arrayLen(arguments.events); i++) {
                    if (arguments.events[i].statement == next.close.statement && !structKeyExists(arguments.events[i], "method")) {
                        arguments.events[i]["method"] = next.close.method;
                    }
                }
            } else if (structKeyExists(next, "add")) {
                // "since": only when something was added after the mark
                if (!structKeyExists(next, "since") || arrayLen(arguments.events) > next.since.at) {
                    arguments.events.append(next.add);
                }
            } else if (variables.chains.isOperator(next.walk ?: "")) {
                widen(next.walk);
                addSteps(todo, steps(next.walk, next.skip));
            } else {
                walk(next.walk, arguments.events, next.skip);
            }
        }
    }

    // the list is taken from its end
    private void function addSteps(required array todo, required array steps) {
        for (var i = arrayLen(arguments.steps); i >= 1; i--) {
            arguments.todo.append(arguments.steps[i]);
        }
    }

    // What one operator is made of, in order: nodes to walk and events to add
    private array function steps(required struct node, required boolean skip) {
        var type = typeOf(arguments.node);
        var op = has(arguments.node, "operator") && isSimpleValue(arguments.node.operator) ? arguments.node.operator : "";
        var found = [];
        if (type == "CastExpression") {
            return [{"walk": arguments.node.argument, "skip": arguments.skip}];
        }
        if (type == "BinaryExpression" && (op == "AND" || op == "OR")) {
            var kind = op == "AND" ? "and" : "or";
            // the whole expression is told by both of its decisions: from the start of the left operand to the end of the right one
            var whole = arguments.skip ? {} : joinSpans(spanOf(arguments.node.left), spanOf(arguments.node.right));
            test(found, arguments.node.left, arguments.skip ? "skip" : "operand", kind, "left", arguments.skip, whole);
            test(found, arguments.node.right, arguments.skip ? "skip" : "operand", kind, "right", arguments.skip, whole);
            return found;
        }
        if (type == "BinaryExpression" && op == "ELVIS") {
            var elvis = event(arguments.skip ? "skip" : "elvis", "elvis", arguments.node);
            // The left side is computed, then tested for null, then the right side is.
            if (!arguments.skip) {
                elvis["parts"] = partsOf([arguments.node.left, arguments.node.right], ["reached", "second"]);
                elvis["condition"] = joinSpans(elvis.parts[1].span, elvis.parts[2].span);
            }
            found = [{"walk": arguments.node.left, "skip": arguments.skip}, {"add": elvis}, {"walk": arguments.node.right, "skip": arguments.skip}];
            // A variable is compiled where it stands; anything else (a call, a ternary, an other ?:, new, a literal, a static access) in
            // a method of its own, whose jumps are listed after those of the statement.
            if (!isVariable(arguments.node.left)) {
                var method = {};
                found.prepend({"open": method});
                found.append({"close": method});
            }
            return found;
        }
        if (type == "BinaryExpression" && arrayFindNoCase(variables.COMPARE, op)) {
            return [{"walk": arguments.node.left, "skip": arguments.skip}, {"walk": arguments.node.right, "skip": arguments.skip}, {"add": event("skip", "compare", arguments.node)}];
        }
        if (type == "UnaryExpression" && op == "NOT") {
            test(found, arguments.node.argument, "skip", "not", "", arguments.skip);
            return found;
        }
        if (type == "ConditionalExpression") {
            var ternary = test(found, arguments.node.test, arguments.skip ? "skip" : "ternary", "ternary", "", arguments.skip);
            if (duplicatedAlternate(arguments.node)) {
                // Lucee before 7.1.2.130 (LDEV-5977) gives the consequent as the alternate too: the real alternate is not in the AST. The
                // test of the ternary is right and has no spans; when the consequent holds jumps of its own the statement is left out,
                // since a real alternate with as many of them would be matched with the wrong source.
                var since = {"at": 0};
                found.append({"mark": since});
                found.append({"walk": arguments.node.consequent, "skip": arguments.skip});
                if (!arguments.skip) {
                    found.append({"add": event("poison", "ternary", arguments.node), "since": since});
                }
                return found;
            }
            if (!arguments.skip) {
                ternary["parts"] = partsOf([arguments.node.consequent, arguments.node.alternate], ["first", "second"]);
                // the whole: from the start of the test to the end of the alternate (nothing when the results are not told apart)
                ternary["condition"] = structIsEmpty(ternary.parts[1].span) || structIsEmpty(ternary.parts[2].span) ? {} : joinSpans(spanOf(arguments.node.test), ternary.parts[2].span);
            }
            found.append({"walk": arguments.node.consequent, "skip": arguments.skip});
            found.append({"walk": arguments.node.alternate, "skip": arguments.skip});
            return found;
        }
        for (var child in children(arguments.node)) {
            found.append({"walk": child.node, "skip": arguments.skip});
        }
        return found;
    }

    // Whether Lucee reads the node as a variable made of names only: a, a.b, a[x], a?.b and the scopes, whatever x is.
    private boolean function isVariable(required any node) {
        var current = arguments.node;
        while (typeOf(current) == "MemberExpression" && !(current.static ?: false)) {
            current = current.object;
        }
        return typeOf(current) == "Identifier";
    }

    // The jumps of a tag loop that are not a decision of the source: before its body and after it. Only the forms that were
    // checked are known (an array has both, a collection the one before, a list the one after); the others are not
    // given any, so a statement with one of them next to a decision is left out.
    private struct function loopJumps(any node) {
        var none = {"before": 0, "after": 0};
        if (typeOf(arguments.node) != "CFMLTag" || !(arguments.node.isBuiltIn ?: false) || arguments.node.name != "loop") {
            return none;
        }
        var names = "";
        for (var attribute in arguments.node.attributes ?: []) {
            names = listAppend(names, isStruct(attribute) && has(attribute, "name") && isSimpleValue(attribute.name) ? lCase(attribute.name) : "?");
        }
        if (listFind(names, "?") || listFind(names, "from") || listFind(names, "to") || listFind(names, "condition") || listFind(names, "query")) {
            return none;
        }
        if (listFind(names, "array")) {
            return {"before": 1, "after": 1};
        }
        if (listFind(names, "collection")) {
            return {"before": 1, "after": 0};
        }
        if (listFind(names, "list")) {
            return {"before": 0, "after": 1};
        }
        return none;
    }

    // try { body } catch (type e) { handler } ...: what Lucee compiles around them, in code order, is
    //   body, one jump (is it an abort?), then for each handler a jump when it has a type, its body, and two jumps at the end
    // and a return in the body is preceded by one jump per try it is in. Shapes that were not checked (a finally, an empty
    // handler, a break or continue in the body, a last statement that is not a plain one) are matched without these jumps (see below).
    private void function visitTry(required struct node, required array events, required boolean skip) {
        var handlers = has(arguments.node, "handlers") && isArray(arguments.node.handlers) ? arguments.node.handlers : [];
        var lastOfBody = has(arguments.node, "body") ? deepestLast(arguments.node.body) : "";
        var lastHandler = arrayLen(handlers) && has(handlers[arrayLen(handlers)], "body") ? deepestLast(handlers[arrayLen(handlers)].body) : "";
        // The two ends are independent: a body that ends with a loop still tells where the jumps after the last handler are.
        var known = has(arguments.node, "body") && arrayLen(handlers) && !has(arguments.node, "finalizer");
        for (var handler in handlers) {
            known = known && has(handler, "body") && !contains(handler.body, "BreakStatement,ContinueStatement");
        }
        known = known && !contains(arguments.node.body ?: {}, "BreakStatement,ContinueStatement");
        if (!known) {
            // A shape that was not checked (a finally, an empty handler): its statements are matched without the jumps of the
            // try, so the ones that carry them do not match and are left out.
            for (var child in children(arguments.node)) {
                walk(child.node, arguments.events, arguments.skip, child.listed);
            }
            return;
        }
        // The jumps after the last statement of the body, and after the last statement of the last handler: two, but the code
        // after the try is only there when something can get to it (not when the body and every handler end with a return).
        // They are on the line where that statement ends, which is where the next token starts when it has no semicolon.
        var reachable = !(endsWithReturn(arguments.node.body) && allEndWithReturn(handlers));
        variables.tryDepth++;
        try {
            walk(arguments.node.body, arguments.events, arguments.skip);
            if (isStruct(lastOfBody)) {
                addNoise(endLineOf(lastOfBody), 1, arguments.events);
            }
            for (var index = 1; index <= arrayLen(handlers); index++) {
                var handler = handlers[index];
                if (isTyped(handler)) {
                    addNoise(catchLine(handler), 1, arguments.events);
                }
                walk(handler.body, arguments.events, arguments.skip);
            }
            if (isStruct(lastHandler)) {
                addNoise(endLineOf(lastHandler), reachable ? 2 : 1, arguments.events);
            }
        } finally {
            variables.tryDepth = variables.tryDepth - 1; // not "--": Lucee 5.3 fails on a decrement of a variables key in a finally ("variable [variables] doesn't exist")
        }
    }

    // jumps that Lucee adds, at a line of the source
    private void function addNoise(required numeric line, required numeric count, required array events) {
        if (arguments.line > 0 && arguments.count > 0) {
            variables.noise.append({"line": arguments.line, "count": arguments.count, "after": arrayLen(arguments.events)});
        }
    }

    private numeric function endLineOf(required struct statement) {
        var bounds = statementBounds(arguments.statement);
        return has(bounds, "end") && isStruct(bounds.end) && has(bounds.end, "line") ? bounds.end.line : 0;
    }

    // the line of catch (type name): where the variable is declared
    private numeric function catchLine(required struct handler) {
        var name = has(arguments.handler, "param") && isStruct(arguments.handler.param) && has(arguments.handler.param, "name") ? arguments.handler.param.name : {};
        return isStruct(name) && has(name, "start") && isStruct(name.start) && has(name.start, "line") ? name.start.line : 0;
    }

    // any is the type that catches everything: the others are tested
    private boolean function isTyped(required struct handler) {
        var type = has(arguments.handler, "param") && isStruct(arguments.handler.param) && has(arguments.handler.param, "type") && isSimpleValue(arguments.handler.param.type) ? arguments.handler.param.type : "";
        return type != "" && type != "any";
    }

    private boolean function endsWithReturn(any block) {
        var body = isStruct(arguments.block) && has(arguments.block, "body") && isArray(arguments.block.body) ? arguments.block.body : [];
        return arrayLen(body) && typeOf(body[arrayLen(body)]) == "ReturnStatement";
    }

    private boolean function allEndWithReturn(required array handlers) {
        for (var handler in arguments.handlers) {
            if (!has(handler, "body") || !endsWithReturn(handler.body)) {
                return false;
            }
        }
        return true;
    }

    // The last statement the code of a block ends with: into a block, and into the last branch of an if. "" when it is not a plain statement.
    private any function deepestLast(any node) {
        var type = typeOf(arguments.node);
        if (type == "BlockStatement") {
            var body = has(arguments.node, "body") && isArray(arguments.node.body) ? arguments.node.body : [];
            return arrayLen(body) ? deepestLast(body[arrayLen(body)]) : "";
        }
        if (type == "IfStatement") {
            if (has(arguments.node, "alternate")) {
                return deepestLast(arguments.node.alternate);
            }
            return has(arguments.node, "consequent") ? deepestLast(arguments.node.consequent) : "";
        }
        if (type == "TryStatement") {
            var handlers = has(arguments.node, "handlers") && isArray(arguments.node.handlers) ? arguments.node.handlers : [];
            if (has(arguments.node, "finalizer") || !arrayLen(handlers) || !has(handlers[arrayLen(handlers)], "body")) {
                return "";
            }
            return deepestLast(handlers[arrayLen(handlers)].body);
        }
        if (reFind("(For|ForIn|ForOf|While|DoWhile|Switch)Statement$", type) || type == "CFMLTag" || !isStruct(arguments.node)) {
            return "";
        }
        return lineOf(statementBounds(arguments.node)) > 0 ? arguments.node : "";
    }

    private any function statementBounds(required struct node) {
        if (typeOf(arguments.node) == "ExpressionStatement" && !has(arguments.node, "start") && has(arguments.node, "expression") && isStruct(arguments.node.expression)) {
            return arguments.node.expression;
        }
        return arguments.node;
    }

    // whether a node, not looking into functions, holds a statement of one of the types
    private boolean function contains(any node, required string types) {
        var todo = isNull(arguments.node) ? [] : [arguments.node];
        while (arrayLen(todo)) {
            var current = todo[arrayLen(todo)];
            arrayDeleteAt(todo, arrayLen(todo));
            if (isArray(current)) {
                for (var item in current) {
                    todo.append(item);
                }
                continue;
            }
            if (!isStruct(current)) {
                continue;
            }
            var type = typeOf(current);
            if (listFind(arguments.types, type)) {
                return true;
            }
            if (reFind("^(Function|ArrowFunction|Closure|Lambda)", type)) {
                continue;
            }
            for (var child in children(current)) {
                todo.append(child.node);
            }
        }
        return false;
    }

    // test(x): the jumps that compute x, then the one that tests its value; that one is the decision of the consumer. Adds the two steps.
    private struct function test(required array steps, any node, required string role, required string kind, required string label, required boolean skip, struct condition = {}) {
        arguments.steps.append({"walk": arguments.node, "skip": arguments.skip});
        var decision = event(arguments.role, arguments.kind, isStruct(arguments.node) ? arguments.node : {}, arguments.label);
        // the operand of AND / OR is what the decision tells about (the parts of a ternary are set by its caller)
        if (arguments.role == "operand") {
            decision["parts"] = partsOf([arguments.node], ["reached"]);
            decision["condition"] = arguments.condition;
        }
        arguments.steps.append({"add": decision});
        return decision;
    }

    // the test of an if / while / for, outside of an expression
    private void function testNow(any node, required array events, required boolean skip) {
        walk(arguments.node, arguments.events, arguments.skip);
        arguments.events.append(event("skip", "test", isStruct(arguments.node) ? arguments.node : {}, ""));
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
