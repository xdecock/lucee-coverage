/**
 * The limit on how deep the logical operators of one expression may nest: a condition chain (a && b && ..., ternaries, elvis). The analysis
 * walks an expression, and a chain that is long enough overflows the stack of the thread. An expression over the limit is replaced, before any
 * walk, by one node of type ChainTooLong that has its positions and nothing under it, and the statement it is in is listed as expression-too-long.
 * The count is the number of and, or, xor, eqv, imp, elvis and ternary operators on the deepest path through an expression; comparisons, not,
 * casts, assignments and other operators are passed through, anything else (a call, a statement) starts again at 0.
 *
 * Nothing here recurses, and the walkers of this folder do not recurse over an expression either: a function of CFML takes so much of the stack
 * that they overflowed at 160 operands on the default 1 MB, and at 20 on 256 KB. The same limit as analysis/ChainLimit.java.
 */
component {

    variables.MAX_CHAIN_OPERATORS = 200;

    /** Replaces, in the tree itself, every expression over the limit. Once for a tree: it is marked. */
    void function apply(required struct ast) {
        if (structKeyExists(arguments.ast, "chainLimited")) {
            return;
        }
        arguments.ast["chainLimited"] = true;
        var over = tooDeep(arguments.ast);
        if (over.isEmpty()) {
            return;
        }
        var todo = [arguments.ast];
        while (arrayLen(todo)) {
            var node = todo[arrayLen(todo)];
            arrayDeleteAt(todo, arrayLen(todo));
            for (var key in keysOf(node)) {
                var child = node[key];
                if (!isStruct(child) && !isArray(child)) {
                    continue;
                }
                if (over.containsKey(child)) {
                    node[key] = leaf(child);
                } else {
                    todo.append(child);
                }
            }
        }
    }

    /** Whether a node is an expression made of others: what the walkers go through with a list of their own instead of recursing. */
    boolean function isOperator(any node) {
        return !isNull(arguments.node) && isStruct(arguments.node) && structKeyExists(arguments.node, "type") && isSimpleValue(arguments.node.type)
            && listFind("BinaryExpression,UnaryExpression,ConditionalExpression,CastExpression,AssignmentExpression", arguments.node.type) > 0;
    }

    /**
     * Widens bounds ({low, high}, -1 for none) to the positions of a node and of everything under it. What a node holds is kept in known, an
     * IdentityHashMap: every operand of a long chain holds the ones before it, and each is asked for its extent.
     */
    void function extent(any node, required struct bounds, required any known) {
        if (isNull(arguments.node) || (!isStruct(arguments.node) && !isArray(arguments.node))) {
            return;
        }
        var todo = [arguments.node];
        while (arrayLen(todo)) {
            var current = todo[arrayLen(todo)];
            if (arguments.known.containsKey(current)) {
                arrayDeleteAt(todo, arrayLen(todo));
                continue;
            }
            var own = {"low": -1, "high": -1};
            var ready = true;
            var isNode = isStruct(current);
            if (isNode) {
                widenTo(own, offsetOf(current, "start"), offsetOf(current, "end"));
            }
            for (var key in keysOf(current)) {
                if (isNode && (key == "start" || key == "end" || key == "type")) {
                    continue;
                }
                var child = current[key];
                if (!isStruct(child) && !isArray(child)) {
                    continue;
                }
                var held = arguments.known.get(child);
                if (isNull(held)) {
                    todo.append(child);
                    ready = false;
                } else if (ready) {
                    widenTo(own, held.low, held.high);
                }
            }
            if (ready) {
                arguments.known.put(current, own);
                arrayDeleteAt(todo, arrayLen(todo));
            }
        }
        var found = arguments.known.get(arguments.node);
        widenTo(arguments.bounds, found.low, found.high);
    }

    private void function widenTo(required struct bounds, required numeric low, required numeric high) {
        if (arguments.low >= 0 && (arguments.bounds.low < 0 || arguments.low < arguments.bounds.low)) {
            arguments.bounds.low = arguments.low;
        }
        if (arguments.high > arguments.bounds.high) {
            arguments.bounds.high = arguments.high;
        }
    }

    private numeric function offsetOf(required struct node, required string key) {
        if (structKeyExists(arguments.node, arguments.key) && !isNull(arguments.node[arguments.key]) && isStruct(arguments.node[arguments.key])
                && structKeyExists(arguments.node[arguments.key], "offset") && !isNull(arguments.node[arguments.key].offset)) {
            return arguments.node[arguments.key].offset;
        }
        return -1;
    }

    // the keys of a struct that hold a value, or the indexes of an array that do
    private array function keysOf(required any node) {
        var keys = [];
        if (isArray(arguments.node)) {
            for (var i = 1; i <= arrayLen(arguments.node); i++) {
                if (arrayIsDefined(arguments.node, i)) {
                    keys.append(i);
                }
            }
            return keys;
        }
        for (var key in arguments.node) {
            if (structKeyExists(arguments.node, key) && !isNull(arguments.node[key])) {
                keys.append(key);
            }
        }
        return keys;
    }

    // the logical nodes with more than the limit of logical operators on a path from them down (an IdentityHashMap used as a set)
    private any function tooDeep(required struct ast) {
        var over = createObject("java", "java.util.IdentityHashMap").init();
        // post-order: a node is met first to add what it holds, then, when that is done, to take the deepest of it
        var depths = createObject("java", "java.util.IdentityHashMap").init();
        var todo = [arguments.ast];
        while (arrayLen(todo)) {
            var node = todo[arrayLen(todo)];
            var ready = true;
            var deepest = 0;
            for (var key in keysOf(node)) {
                var child = node[key];
                if (!isStruct(child) && !isArray(child)) {
                    continue;
                }
                var held = depths.get(child);
                if (isNull(held)) {
                    todo.append(child);
                    ready = false;
                } else if (held > deepest) {
                    deepest = held;
                }
            }
            if (!ready) {
                continue;
            }
            arrayDeleteAt(todo, arrayLen(todo));
            var logical = isLogical(node);
            var depth = logical ? deepest + 1 : (isArray(node) || isOperator(node) ? deepest : 0);
            depths.put(node, depth);
            if (logical && depth > variables.MAX_CHAIN_OPERATORS) {
                over.put(node, true);
            }
        }
        return over;
    }

    private boolean function isLogical(required any node) {
        if (!isStruct(arguments.node) || !structKeyExists(arguments.node, "type") || !isSimpleValue(arguments.node.type)) {
            return false;
        }
        if (arguments.node.type == "ConditionalExpression") {
            return true;
        }
        var op = structKeyExists(arguments.node, "operator") && isSimpleValue(arguments.node.operator) ? arguments.node.operator : "";
        return arguments.node.type == "BinaryExpression" && listFindNoCase("AND,OR,XOR,EQV,IMP,ELVIS", op) > 0;
    }

    // the node that stands for an expression: from the first position in it to the last
    private struct function leaf(required any expression) {
        var found = {"type": "ChainTooLong"};
        var todo = [arguments.expression];
        while (arrayLen(todo)) {
            var node = todo[arrayLen(todo)];
            arrayDeleteAt(todo, arrayLen(todo));
            if (isStruct(node)) {
                var from = offsetOf(node, "start");
                if (from >= 0 && (!structKeyExists(found, "start") || from < found.start.offset)) {
                    found["start"] = node.start;
                }
                var to = offsetOf(node, "end");
                if (to >= 0 && (!structKeyExists(found, "end") || to > found.end.offset)) {
                    found["end"] = node.end;
                }
            }
            for (var key in keysOf(node)) {
                if (isStruct(node) && (key == "start" || key == "end")) {
                    continue;
                }
                if (isStruct(node[key]) || isArray(node[key])) {
                    todo.append(node[key]);
                }
            }
        }
        return found;
    }

}
