package io.github.xdecock.luceecoverage.analysis;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What the AST of the running engine is like, found by parsing a tiny source of ours ({@link #SOURCE}) and looking at the tree: a feature
 * test, so that no version number is needed to know what the analysis can do on a Lucee 7.0.x (see docs/usage.md, capabilities()).
 * The same rule is in cfml/EngineProbe.cfc, which stays the reference.
 */
public final class EngineProbe {

    /** The source that is parsed: one component with one ternary. */
    public static final String SOURCE = "component { function f(b) { return b ? 1 : 2; } }";

    private EngineProbe() {
    }

    /**
     * @param ast the parse of {@link #SOURCE}
     * @return {positions: the nodes have positions the analysis can use (the root has one, it is not wrapped in a cfscript tag, the ternary
     *         and its parts have offsets); ternaryDuplicated: the ternary has the same start for its consequent and its alternate (LDEV-5977)}
     */
    public static Map<String, Object> inspect(Object ast) {
        Map<String, Object> found = new LinkedHashMap<>();
        Object ternary = findTernary(ast);
        boolean positioned = Ast.isStruct(ast) && offsetOf(ast) >= 0 && !hasScriptWrapper(ast) && ternary != null
            && offsetOf(Ast.get(ternary, "test")) >= 0 && offsetOf(Ast.get(ternary, "consequent")) >= 0;
        found.put("positions", positioned);
        found.put("ternaryDuplicated", ternary != null && Expressions.duplicatedAlternate(Ast.map(ternary)));
        return found;
    }

    private static int offsetOf(Object node) {
        Object start = Ast.get(node, "start");
        return Ast.isStruct(start) ? Ast.intOf(start, "offset") : -1;
    }

    /** Lucee 7.0.0.395 puts a cfscript tag as long as the file in front of the component: the positions of the tree are not the ones of the source. */
    private static boolean hasScriptWrapper(Object root) {
        Object body = Ast.get(root, "body");
        if (body instanceof List) {
            for (Object item : (List<?>) body) {
                if (Ast.isType(item, "CFMLTag") && "script".equalsIgnoreCase(Ast.text(item, "name", ""))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Object findTernary(Object node) {
        if (node instanceof Map) {
            if (Ast.isType(node, "ConditionalExpression")) {
                return node;
            }
            for (Object child : ((Map<?, ?>) node).values()) {
                Object found = findTernary(child);
                if (found != null) {
                    return found;
                }
            }
        } else if (node instanceof List) {
            for (Object child : (List<?>) node) {
                Object found = findTernary(child);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }
}
