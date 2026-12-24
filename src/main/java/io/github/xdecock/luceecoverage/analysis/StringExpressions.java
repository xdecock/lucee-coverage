package io.github.xdecock.luceecoverage.analysis;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The expressions Lucee evaluates from a string at run time (cfloop condition="a and b"): the bytecode has no jump for what is inside, so
 * their branches cannot be counted, and the analysis only says where one would have been. A port of cfml/StringExpressions.cfc.
 */
public final class StringExpressions {

    private static final Pattern QUOTED = Pattern.compile("\"[^\"]*\"|'[^']*'");
    private static final Pattern BRANCH = Pattern.compile("(^|[^\\w.])(and|or)([^\\w(]|$)|&&|\\|\\||\\?(?!\\.)", Pattern.CASE_INSENSITIVE);

    private StringExpressions() {
    }

    /** The lines of the string expressions that hold a logical operator or a ternary (a branch if it were compiled). */
    public static List<Integer> lines(Object ast) {
        List<Integer> found = new ArrayList<>();
        ChainLimit.apply(ast);
        scan(ast, found);
        return found;
    }

    private static void scan(Object node, List<Integer> found) {
        if (node instanceof List) {
            for (Object item : (List<?>) node) {
                scan(item, found);
            }
            return;
        }
        Map<String, Object> map = Ast.map(node);
        if (map == null) {
            return;
        }
        if (Ast.isType(map, "CFMLTag") && Ast.text(map, "name", "").equalsIgnoreCase("loop")) {
            for (Object attribute : Ast.listOrEmpty(map.get("attributes"))) {
                Object value = Ast.get(attribute, "value");
                if (Ast.isStruct(attribute) && Ast.text(attribute, "name", "").equalsIgnoreCase("condition") && Ast.isStruct(value)
                    && Ast.isType(value, "StringLiteral") && (Ast.isTrue(Ast.get(value, "hasBranch")) || branches(Ast.text(value, "value", "")))) {
                    int line = Ast.lineOf(value);
                    found.add(line > 0 ? line : Ast.lineOf(map));
                }
            }
        }
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            Object child = entry.getValue();
            if (!Ast.isPositionKey(entry.getKey()) && (child instanceof Map || child instanceof List)) {
                scan(child, found);
            }
        }
    }

    // and, or, && , || and ? (a ternary or an elvis, not the safe navigation ?.) outside the quoted strings
    static boolean branches(String text) {
        return BRANCH.matcher(QUOTED.matcher(text).replaceAll("''")).find();
    }
}
