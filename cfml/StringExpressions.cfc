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
        var found = [];
        scan(arguments.ast, found);
        return found;
    }

    private void function scan(any node, required array found) {
        if (isArray(arguments.node)) {
            for (var item in arguments.node) {
                scan(item, arguments.found);
            }
            return;
        }
        if (!isStruct(arguments.node)) {
            return;
        }
        if (isTag(arguments.node, "loop")) {
            for (var attribute in arguments.node.attributes ?: []) {
                if (isStruct(attribute) && isSimpleValue(attribute.name ?: "") && (attribute.name ?: "") == "condition" && isStruct(attribute.value ?: "") && isSimpleValue(attribute.value.type ?: "") && (attribute.value.type ?: "") == "StringLiteral"
                    && branches(attribute.value.value ?: "")) {
                    arguments.found.append(lineOf(attribute.value) ?: lineOf(arguments.node));
                }
            }
        }
        for (var key in arguments.node) {
            if (key != "start" && key != "end" && !isNull(arguments.node[key]) && !isSimpleValue(arguments.node[key])) {
                scan(arguments.node[key], arguments.found);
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
