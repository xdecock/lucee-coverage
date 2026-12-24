/**
 * Finds the expressions Lucee evaluates from a string at run time: the page's bytecode has no jump for what is inside, so the
 * branches of such an expression cannot be counted (cfloop condition="a and b", whose attribute is a string, not an expression:
 * a cfif or cfwhile condition is compiled, and cfscript has no loop condition, it has while). The component only says where
 * a branch would have been, so that "no branch" and "not measured" are told apart. The reason that goes with it is "string-expression".
 */
component {

    /**
     * @ast the parse of the file (astFromPath)
     * @return array of the lines of the string expressions that hold a logical operator or a ternary (a branch if it were compiled)
     */
    array function lines(required any ast) {
        if (isStruct(arguments.ast)) {
            new ChainLimit().apply(arguments.ast);
        }
        var found = [];
        scan(arguments.ast, found);
        return found;
    }

    // In the order of the tree, without recursion: what is left to look at is kept in a list, taken from its end.
    private void function scan(required any node, required array found) {
        var todo = [arguments.node];
        while (arrayLen(todo)) {
            var current = todo[arrayLen(todo)];
            arrayDeleteAt(todo, arrayLen(todo));
            var held = [];
            if (isArray(current)) {
                for (var item in current) {
                    held.append(item);
                }
            } else if (isStruct(current)) {
                if (isTag(current, "loop")) {
                    for (var attribute in current.attributes ?: []) {
                        if (isStruct(attribute) && isSimpleValue(attribute.name ?: "") && (attribute.name ?: "") == "condition" && isStruct(attribute.value ?: "") && isSimpleValue(attribute.value.type ?: "") && (attribute.value.type ?: "") == "StringLiteral"
                            && branches(attribute.value.value ?: "")) {
                            var line = lineOf(attribute.value);
                            arguments.found.append(line > 0 ? line : lineOf(current));
                        }
                    }
                }
                for (var key in current) {
                    if (key != "start" && key != "end" && !isNull(current[key]) && !isSimpleValue(current[key])) {
                        held.append(current[key]);
                    }
                }
            }
            for (var i = arrayLen(held); i >= 1; i--) {
                todo.append(held[i]);
            }
        }
    }

    private boolean function isTag(required struct node, required string name) {
        return isSimpleValue(arguments.node.type ?: "") && arguments.node.type == "CFMLTag" && isSimpleValue(arguments.node.name ?: "") && lcase(arguments.node.name ?: "") == arguments.name;
    }

    private numeric function lineOf(struct node) {
        return isStruct(arguments.node.start ?: "") ? arguments.node.start.line ?: 0 : 0;
    }

    // and, or, && , || and ? (a ternary or an elvis, not the safe navigation ?.) outside the quoted strings
    private boolean function branches(required string text) {
        var code = arguments.text.reReplace("""[^""]*""|'[^']*'", "''", "all");
        return code.reFindNoCase("(^|[^\w.])(and|or)([^\w(]|$)|&&|\|\||\?(?!\.)") > 0;
    }

}
