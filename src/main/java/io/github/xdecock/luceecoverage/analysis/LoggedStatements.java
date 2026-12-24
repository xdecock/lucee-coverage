package io.github.xdecock.luceecoverage.analysis;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;

/** The "not-instrumented" rule: whether a page has statements Lucee logs when the execution log is on (Coverage.cfc hasLoggedStatements()). */
public final class LoggedStatements {

    private LoggedStatements() {
    }

    /** As {@link #has(Object, boolean)} for an agent that does not log the statements of a component outside its functions (the bundle). */
    public static boolean has(Object ast) {
        return has(ast, false);
    }

    /**
     * @param ast the (converted) parse of a page that logged nothing
     * @param pseudoConstructorLogged whether the statements of a component outside its functions are logged (the agent rewrites Lucee's
     *        {@code ExpressionUtil} for them, see {@code PseudoConstructor}): then one of them is a statement the page should have logged
     */
    public static boolean has(Object ast, boolean pseudoConstructorLogged) {
        List<Object> body = Ast.listOrEmpty(Ast.get(ast, "body"));
        Object first = body.isEmpty() ? null : body.get(0);
        boolean component = Ast.isType(first, "CFMLTag") && Ast.text(first, "name", "").equalsIgnoreCase("component");
        boolean isClass = component || Ast.isType(first, "CFMLTag") && Ast.text(first, "name", "").equalsIgnoreCase("interface");
        if (component && pseudoConstructorLogged && hasPseudoConstructorStatement(first)) {
            return true;
        }
        return isClass ? containsFunctionBody(ast) : hasContent(body);
    }

    /**
     * Whether a component has, directly in its body, a statement the agent logs: anything but a function, whitespace between tags,
     * and an {@code import}. A {@code static { }} block (a block of its own in the body) counts when it has a statement: the agent
     * logs it too (see {@code PseudoConstructor}), once per initialisation of the class.
     */
    private static boolean hasPseudoConstructorStatement(Object component) {
        Object block = Ast.get(component, "body");
        List<Object> statements = Ast.isStruct(block) && !Ast.isType(block, "BlockStatement") ? java.util.Collections.singletonList(block)
            : Ast.listOrEmpty(Ast.get(block, "body"));
        for (Object statement : statements) {
            String type = Ast.typeOf(statement);
            if (type.equals("FunctionDeclaration")) {
                continue;
            }
            if (type.equals("BlockStatement")) {
                if (hasContent(Ast.listOrEmpty(Ast.get(statement, "body")))) {
                    return true;
                }
                continue;
            }
            if (Ast.isType(statement, "CFMLTag")) {
                String name = Ast.text(statement, "name", "");
                if (name.equalsIgnoreCase("function") || name.equalsIgnoreCase("import")) {
                    continue;
                }
            }
            if (hasContent(java.util.Collections.singletonList(statement))) {
                return true;
            }
        }
        return false;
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
