package io.github.xdecock.luceecoverage.analysis;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;

/** The "not-instrumented" rule: whether a page has statements Lucee logs when the execution log is on (Coverage.cfc hasLoggedStatements()). */
public final class LoggedStatements {

    private LoggedStatements() {
    }

    /** @param ast the (converted) parse of a page that logged nothing */
    public static boolean has(Object ast) {
        List<Object> body = Ast.listOrEmpty(Ast.get(ast, "body"));
        Object first = body.isEmpty() ? null : body.get(0);
        boolean isClass = Ast.isType(first, "CFMLTag")
            && (Ast.text(first, "name", "").equalsIgnoreCase("component") || Ast.text(first, "name", "").equalsIgnoreCase("interface"));
        return isClass ? containsFunctionBody(ast) : hasContent(body);
    }

    // Whether some function in the node has a statement in its body. No recursion: an expression can be very deep.
    private static boolean containsFunctionBody(Object root) {
        Deque<Object> todo = new ArrayDeque<>();
        todo.push(root);
        while (!todo.isEmpty()) {
            Object node = todo.pop();
            Iterable<?> children = node instanceof List ? (List<?>) node : ((Map<?, ?>) node).values();
            for (Object child : children) {
                if (child instanceof Map || child instanceof List) {
                    todo.push(child);
                }
            }
            String type = Ast.typeOf(node); // a parameter's type is a node
            boolean function = type.equals("CFMLTag") ? Ast.text(node, "name", "").equalsIgnoreCase("function")
                : (type.contains("Function") || type.contains("Closure") || type.contains("Lambda") || type.contains("Arrow"));
            if (function) {
                Object body = Ast.get(node, "body");
                if (Ast.isStruct(body) && !Ast.isType(body, "BlockStatement") && !((Map<?, ?>) body).isEmpty()) {
                    return true; // a lambda's expression
                }
                if (Ast.isStruct(body) && hasContent(Ast.listOrEmpty(Ast.get(body, "body")))) {
                    return true;
                }
            }
        }
        return false;
    }

    // Whether statements hold something other than whitespace between tags.
    private static boolean hasContent(List<Object> statements) {
        for (Object statement : statements) {
            Object expression = Ast.get(statement, "expression");
            boolean text = Ast.isType(statement, "ExpressionStatement") && Ast.isType(expression, "StringLiteral");
            if (!text || !Ast.text(expression, "value", "x").trim().isEmpty()) {
                return true;
            }
        }
        return false;
    }
}
