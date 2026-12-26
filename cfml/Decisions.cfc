/**
 * Finds the decisions of a CFML source file (if / else if / else, switch, loops, catch; script and tag forms) and the
 * statement that starts each of their arms, from a parse of the source (Lucee 7.0.0.296 and later: astFromPath()).
 * Counting how often each arm ran from the recorded hits is a separate step (see docs/branch-coverage-design.md).
 *
 * A decision is a struct:
 *   kind    "if", "switch", "loop" or "catch"
 *   line    line of the decision in the source
 *   offset  source offset Lucee logs for the decision itself (how often it was reached), or null for an else if / cfelseif,
 *           which Lucee does not log: it is reached when its parent decision ran and the parent's first arm did not
 *   parent  1-based index (in the returned array) of the decision that an else if hangs from, or 0
 *   condition  {from: {line, column, offset}, to: {...}}: where the tested expression is (see Spans.condition()), absent when the decision has
 *           none (a catch, a for-in) or no usable range
 *   arms    array of {label, offset, exact, implicit}: offset is the first statement Lucee logs in the arm (its hits are the
 *           arm's), or null; exact is false when that statement can run more than once per time the arm is entered (it was
 *           found inside a loop with no position of its own, a do-while), so its hits only say whether the arm ran, not
 *           how often; implicit marks the else of an if without else block, which ran when the decision was
 *           reached and its first arm did not; a null offset that is not implicit is an empty arm, not measurable
 */
component {

    /**
     * @path    the source file
     * @offsets struct whose keys are the statement offsets Lucee can log for the file (offsets.json, "offsets"); an arm
     *          starts at the first of its statements that is in there
     * @ast     the parse of the file when the caller has it already (it is shared with Expressions.find()); parsed here when not given
     * @return array of decisions, an else if after the decision it belongs to
     */
    array function find(required string path, required struct offsets, any ast) {
        variables.logged = arguments.offsets;
        variables.decisions = [];
        variables.elseIf = new ElseIf(arguments.path);
        variables.spans = "";
        variables.extents = createObject("java", "java.util.IdentityHashMap").init();
        variables.chains = new ChainLimit();
        var tree = isNull(arguments.ast) ? astFromPath(arguments.path) : arguments.ast;
        walk(tree);
        return variables.decisions;
    }

    private void function walk(required any node) {
        if (isArray(arguments.node)) {
            for (var child in arguments.node) {
                walk(child);
            }
            return;
        }
        if (!isStruct(arguments.node)) {
            return;
        }
        if (variables.chains.isOperator(arguments.node)) {
            operators(arguments.node);
            return;
        }
        var type = typeOf(arguments.node);
        switch (type) {
            case "IfStatement":
                scriptIf(arguments.node);
                return;
            case "SwitchStatement":
                scriptSwitch(arguments.node);
                break;
            case "ForStatement": case "ForOfStatement": case "ForInStatement": case "WhileStatement":
                add("loop", arguments.node, [arm("body", statements(arguments.node, "body"))], 0, scriptCondition(arguments.node, "test"));
                break;
            case "DoWhileStatement":
                scriptDoWhile(arguments.node);
                break;
            case "TryStatement":
                scriptTry(arguments.node);
                break;
            case "CFMLTag":
                if (arguments.node.isBuiltIn ?: false) {
                    switch (arguments.node.name) {
                        case "if":
                            tagIf(arguments.node);
                            return;
                        case "switch":
                            tagSwitch(arguments.node);
                            break;
                        case "loop":
                            add("loop", arguments.node, [arm("body", statements(arguments.node, "body"))], 0, tagAttribute(arguments.node, "condition"));
                            break;
                        case "try":
                            tagTry(arguments.node);
                            break;
                    }
                }
                break;
        }
        for (var key in arguments.node) {
            if (key != "start" && key != "end" && has(arguments.node, key)) {
                walk(arguments.node[key]);
            }
        }
    }

    // What an expression holds, in order, without recursing over the operators (a chain is as deep as it is long).
    private void function operators(required struct node) {
        var todo = [arguments.node];
        while (arrayLen(todo)) {
            var current = todo[arrayLen(todo)];
            arrayDeleteAt(todo, arrayLen(todo));
            if (!variables.chains.isOperator(current)) {
                walk(current);
                continue;
            }
            var held = [];
            for (var key in current) {
                if (key != "start" && key != "end" && has(current, key)) {
                    held.append(current[key]);
                }
            }
            for (var i = arrayLen(held); i >= 1; i--) {
                todo.append(held[i]);
            }
        }
    }

    // if (a) {...} else if (b) {...} else {...}: the else if is an IfStatement without a position, in "alternate"
    private void function scriptIf(required struct node) {
        var parent = 0;
        var current = arguments.node;
        while (true) {
            var alternate = has(current, "alternate") ? current.alternate : javacast("null", "");
            var chained = !isNull(alternate) && typeOf(alternate) == "IfStatement";
            var id = add(
                "if", current,
                [arm("then", statements(current, "consequent")), elseArm(isNull(alternate) || chained ? [] : statements(current, "alternate"), isNull(alternate) || chained)],
                parent, scriptCondition(current, "test")
            );
            walk(current.test);
            walk(current.consequent);
            if (!chained) {
                if (!isNull(alternate)) {
                    walk(alternate);
                }
                return;
            }
            parent = id;
            current = alternate;
        }
    }

    // The tag form of if: one flat body, the cfelseif and cfelse tags separate the arms
    private void function tagIf(required struct node) {
        var parts = [[]]; // statements of each arm: then, then of each elseif, else (when there is one)
        var markers = []; // the cfelseif / cfelse tags, one per arm after the first
        for (var child in tagBody(arguments.node)) {
            if (typeOf(child) == "CFMLTag" && listFindNoCase("elseif,else", child.name ?: "") && (child.isBuiltIn ?: false)) {
                markers.append(child);
                parts.append([]);
            } else {
                parts[arrayLen(parts)].append(child);
            }
        }
        var hasElse = arrayLen(markers) > 0 && markers[arrayLen(markers)].name == "else";
        var conditions = arrayLen(markers) - (hasElse ? 1 : 0) + 1;
        var parent = 0;
        for (var i = 1; i <= conditions; i++) {
            var last = i == conditions;
            var tag = i == 1 ? arguments.node : markers[i - 1];
            parent = add(
                "if", tag,
                [arm("then", parts[i]), last && hasElse ? arm("else", parts[arrayLen(parts)]) : elseArm([], true)],
                parent, tagExpression(tag, "condition")
            );
        }
        walk(arguments.node.attributes);
        for (var child in tagBody(arguments.node)) {
            walk(child);
        }
    }

    private void function scriptSwitch(required struct node) {
        var arms = [];
        for (var case in arguments.node.cases) {
            arms.append(arm(has(case, "test") ? "case" : "default", statements(case, "consequent")));
        }
        add("switch", arguments.node, arms, 0, scriptCondition(arguments.node, "discriminant"));
    }

    // The tag form of switch: the cfcase and cfdefaultcase tags are in the body, with whitespace text between them
    private void function tagSwitch(required struct node) {
        var arms = [];
        for (var child in tagBody(arguments.node)) {
            if (typeOf(child) == "CFMLTag" && listFindNoCase("case,defaultcase", child.name ?: "") && (child.isBuiltIn ?: false)) {
                arms.append(arm(child.name == "case" ? "case" : "default", tagBody(child)));
            }
        }
        add("switch", arguments.node, arms, 0, tagAttribute(arguments.node, "expression"));
    }

    private void function scriptTry(required struct node) {
        var arms = [];
        for (var handler in arguments.node.handlers ?: []) {
            arms.append(arm("catch", statements(handler, "body")));
        }
        if (arrayLen(arms)) {
            add("catch", arguments.node, arms);
        }
    }

    // The tag form of try: the cfcatch tags are in the body next to the statements that are tried
    private void function tagTry(required struct node) {
        var arms = [];
        for (var child in tagBody(arguments.node)) {
            if (typeOf(child) == "CFMLTag" && (child.name ?: "") == "catch" && (child.isBuiltIn ?: false)) {
                arms.append(arm("catch", tagBody(child)));
            }
        }
        if (arrayLen(arms)) {
            add("catch", arguments.node, arms);
        }
    }

    /**
     * do { ... } while (c): the node has no position, so Lucee logs nothing for the loop itself and how often it was reached is
     * unknown (n/a). Its body arm is the first statement of the body, whose hits are the iterations: covered when the loop ran.
     * The decision is put on the line of that statement (the line of the while is not a statement, so it would add a line
     * that is not executable).
     */
    private void function scriptDoWhile(required struct node) {
        var arms = [arm("body", statements(arguments.node, "body"))];
        var first = statements(arguments.node, "body");
        var position = arrayLen(first) && has(first[1], "start") ? first[1].start : arguments.node.test.start;
        var decision = {"kind": "loop", "line": position.line, "parent": 0, "arms": arms};
        var condition = scriptCondition(arguments.node, "test");
        if (!structIsEmpty(condition)) {
            decision["condition"] = condition;
        }
        variables.decisions.append(decision);
    }

    /** Appends a decision and returns its index. A decision with a parent is an else if: it has no offset of its own. */
    private numeric function add(required string kind, required struct node, required array arms, numeric parent = 0, struct condition = {}) {
        var position = has(arguments.node, "start") ? arguments.node.start : arguments.node.test.start;
        var line = position.line;
        if (!has(arguments.node, "start")) {
            // an else if is on the line of its if, which is not the one of its test when the condition starts on the next line
            line = variables.elseIf.line(position.offset, line);
        }
        var decision = {"kind": arguments.kind, "line": line, "parent": arguments.parent, "arms": arguments.arms};
        if (arguments.parent == 0) {
            decision["offset"] = position.offset;
        }
        if (!structIsEmpty(arguments.condition)) {
            decision["condition"] = arguments.condition;
        }
        variables.decisions.append(decision);
        return arrayLen(variables.decisions);
    }

    // ---- the tested expression of a decision (see Spans.condition) ----

    private any function spansOf() {
        if (!isObject(variables.spans)) {
            variables.spans = new Spans(variables.elseIf.text());
        }
        return variables.spans;
    }

    // the widest range of a node and of everything under it (the parser's own range of an expression can be short)
    private void function extent(any node, required struct bounds) {
        if (!isNull(arguments.node)) {
            variables.chains.extent(arguments.node, arguments.bounds, variables.extents);
        }
    }

    /** The condition of a statement written with brackets: the range of its test, without the brackets of the statement; {} when there is no test or no usable range. */
    private struct function scriptCondition(required struct node, required string key) {
        if (!has(arguments.node, arguments.key)) {
            return {};
        }
        var bounds = {"low": -1, "high": -1};
        extent(arguments.node[arguments.key], bounds);
        return bounds.low < 0 || bounds.high <= bounds.low ? {} : spansOf().condition(bounds.low, bounds.high);
    }

    private struct function attributeOf(required struct tag, required string name) {
        for (var attribute in has(arguments.tag, "attributes") ? arguments.tag.attributes : []) {
            if (isStruct(attribute) && (attribute.name ?: "") == arguments.name) {
                return attribute;
            }
        }
        return {};
    }

    /** The condition of a tag whose expression is not in quotes (cfif, cfelseif): its brackets are the expression's own. */
    private struct function tagExpression(required struct tag, required string name) {
        var attribute = attributeOf(arguments.tag, arguments.name);
        if (structIsEmpty(attribute) || !has(attribute, "value")) {
            return {};
        }
        var bounds = {"low": -1, "high": -1};
        extent(attribute.value, bounds);
        if (bounds.low < 0 || bounds.high <= bounds.low) {
            return {};
        }
        var range = spansOf().complete(bounds.low, bounds.high);
        return structIsEmpty(range) ? {} : {"from": spansOf().position(range.from), "to": spansOf().position(range.to)};
    }

    /** The condition of a tag given as an attribute in quotes (cfloop condition=, cfswitch expression=): the text between the quotes. */
    private struct function tagAttribute(required struct tag, required string name) {
        if (structIsEmpty(attributeOf(arguments.tag, arguments.name)) || !has(arguments.tag, "start")) {
            return {};
        }
        return spansOf().attribute(arguments.tag.start.offset, arguments.name);
    }

    private struct function arm(required string label, required array statements) {
        variables.exact = true;
        var offset = firstLogged(arguments.statements);
        var arm = {"label": arguments.label, "exact": variables.exact, "implicit": false};
        if (!isNull(offset)) {
            arm["offset"] = offset;
        }
        return arm;
    }

    /** The else of an if: an else block, or (nothing to find) the implicit one. */
    private struct function elseArm(required array statements, required boolean implicit) {
        return arguments.implicit ? {"label": "else", "exact": true, "implicit": true} : arm("else", arguments.statements);
    }

    /** The statements of an arm: the ones of its block, or the single statement of a braceless arm. */
    private array function statements(required struct node, required string key) {
        if (!has(arguments.node, arguments.key)) {
            return [];
        }
        var body = arguments.node[arguments.key];
        return typeOf(body) == "BlockStatement" ? body.body : [body];
    }

    private array function tagBody(required struct node) {
        return has(arguments.node, "body") ? arguments.node.body.body : [];
    }

    /**
     * The offset of the first statement of an arm that Lucee logs. A node may have no position, or none that is logged
     * (a do-while, a declaration): then its own statements are tried.
     */
    private any function firstLogged(required array nodes) {
        for (var node in arguments.nodes) {
            if (!isStruct(node)) {
                continue;
            }
            if (has(node, "start")) {
                if (structKeyExists(variables.logged, node.start.offset)) {
                    return node.start.offset;
                }
                var visible = visibleText(node, node.start.offset);
                if (visible >= 0) {
                    return visible;
                }
            }
            for (var key in ["body", "consequent"]) {
                if (has(node, key)) {
                    var found = firstLogged(typeOf(node[key]) == "BlockStatement" ? node[key].body : [node[key]]);
                    if (!isNull(found)) {
                        variables.exact = false;
                        return found;
                    }
                }
            }
        }
        return javacast("null", "");
    }

    // The text between two tags is listed at its first visible character (Coverage.offsetHits), not where the parser says it starts: that
    // offset for a statement that is such a text, or -1.
    private numeric function visibleText(required struct node, required numeric start) {
        if (!has(arguments.node, "expression") || typeOf(arguments.node.expression) != "StringLiteral" || !reFind("\S", arguments.node.expression.value ?: "")) {
            return -1;
        }
        var source = variables.elseIf.text();
        var at = arguments.start; // 0-based
        var depth = 0; // CFML comments nest
        while (at < len(source)) {
            if (mid(source, at + 1, 5) == "<!---") {
                depth++;
                at += 5;
            } else if (depth > 0 && mid(source, at + 1, 4) == "--->") {
                depth--;
                at += 4;
            } else if (depth > 0 || !reFind("\S", mid(source, at + 1, 1))) {
                at++;
            } else {
                return structKeyExists(variables.logged, at) ? at : -1;
            }
        }
        return -1;
    }

    /**
     * Whether a struct has a key with a value. With full null support (this.nullSupport) a key can exist and hold null, and
     * the parse does that (the test of a default case, the alternate of an if without else), so structKeyExists() alone is not enough.
     */
    private boolean function has(required any node, required string key) {
        return isStruct(arguments.node) && structKeyExists(arguments.node, arguments.key) && !isNull(arguments.node[arguments.key]);
    }

    private string function typeOf(required any node) {
        return has(arguments.node, "type") && isSimpleValue(arguments.node.type) ? arguments.node.type : "";
    }

}
