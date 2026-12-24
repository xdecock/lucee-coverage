package io.github.xdecock.luceecoverage.analysis;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The limit on how deep the logical operators of one expression may nest: a condition chain ({@code a && b && ...}, ternaries, elvis). The
 * analysis walks an expression recursively, so a chain that is long enough overflows the stack of the thread. An expression over the limit is
 * replaced, before any walk, by one node of type {@link #TYPE} that has its positions and nothing under it, and the statement it is in is listed
 * as {@link #REASON}. Everything here iterates. The same as cfml/ChainLimit.cfc.
 *
 * <p>The count is the number of {@code and, or, xor, eqv, imp}, elvis and ternary operators on the deepest path through an expression;
 * comparisons, {@code not}, casts, assignments and other operators are passed through, anything else (a call, a statement) starts again at 0.
 */
public final class ChainLimit {

    /**
     * The most that may nest. The first recursion to give way is Lucee's own compiler: about 2000 operands on the default 1 MB stack, 840 on 512
     * KB and 300 on 256 KB (Lucee 7.1, measured); the analysis in Java about 2600, 1150 and 500.
     */
    public static final int MAX_CHAIN_OPERATORS = 200;

    /** The type of the node that stands for an expression over the limit. */
    static final String TYPE = "ChainTooLong";

    /** The reason of {@code getBranchesNotMeasured()} for a statement that holds one. */
    public static final String REASON = "expression-too-long";

    private ChainLimit() {
    }

    /** Replaces, in the tree itself, every expression over the limit. Applying it again changes nothing. */
    static void apply(Object ast) {
        Set<Object> over = tooDeep(ast);
        if (over.isEmpty()) {
            return;
        }
        Deque<Object> todo = new ArrayDeque<>();
        todo.push(ast);
        while (!todo.isEmpty()) {
            Object node = todo.pop();
            if (node instanceof List) {
                @SuppressWarnings("unchecked")
                List<Object> list = (List<Object>) node;
                for (int i = 0; i < list.size(); i++) {
                    Object child = list.get(i);
                    if (over.contains(child)) {
                        list.set(i, leaf(child));
                    } else if (child instanceof Map || child instanceof List) {
                        todo.push(child);
                    }
                }
                continue;
            }
            for (Map.Entry<String, Object> entry : Ast.map(node).entrySet()) {
                Object child = entry.getValue();
                if (over.contains(child)) {
                    entry.setValue(leaf(child));
                } else if (child instanceof Map || child instanceof List) {
                    todo.push(child);
                }
            }
        }
    }

    /** The logical nodes with more than the limit of logical operators on a path from them down. */
    private static Set<Object> tooDeep(Object ast) {
        Set<Object> over = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
        // post-order: a node is met first to push what it holds, then, when that is done, to take the deepest of it
        Map<Object, Integer> depths = new IdentityHashMap<>();
        Deque<Object> todo = new ArrayDeque<>();
        todo.push(ast);
        while (!todo.isEmpty()) {
            Object node = todo.peek();
            boolean ready = true;
            int deepest = 0;
            for (Object child : children(node)) {
                Integer depth = depths.get(child);
                if (depth == null) {
                    todo.push(child);
                    ready = false;
                } else {
                    deepest = Math.max(deepest, depth);
                }
            }
            if (!ready) {
                continue;
            }
            todo.pop();
            for (Object child : children(node)) {
                depths.remove(child); // a tree: nothing else asks for it
            }
            boolean logical = isLogical(node);
            int depth = logical ? deepest + 1 : node instanceof List || isExpression(node) ? deepest : 0;
            depths.put(node, depth);
            if (logical && depth > MAX_CHAIN_OPERATORS) {
                over.add(node);
            }
        }
        return over;
    }

    private static List<Object> children(Object node) {
        List<Object> found = new java.util.ArrayList<>();
        Iterable<?> values = node instanceof List ? (List<?>) node : node instanceof Map ? ((Map<?, ?>) node).values() : Collections.emptyList();
        for (Object value : values) {
            if (value instanceof Map || value instanceof List) {
                found.add(value);
            }
        }
        return found;
    }

    private static boolean isLogical(Object node) {
        String type = Ast.typeOf(node);
        if (type.equals("ConditionalExpression")) {
            return true;
        }
        if (!type.equals("BinaryExpression")) {
            return false;
        }
        String op = Ast.text(node, "operator", "").toUpperCase(java.util.Locale.ROOT);
        return op.equals("AND") || op.equals("OR") || op.equals("XOR") || op.equals("EQV") || op.equals("IMP") || op.equals("ELVIS");
    }

    private static boolean isExpression(Object node) {
        String type = Ast.typeOf(node);
        return type.equals("BinaryExpression") || type.equals("UnaryExpression") || type.equals("CastExpression") || type.equals("AssignmentExpression");
    }

    // the node that stands for an expression: from the first position in it to the last
    private static Map<String, Object> leaf(Object expression) {
        Object start = null;
        Object end = null;
        Deque<Object> todo = new ArrayDeque<>();
        todo.push(expression);
        while (!todo.isEmpty()) {
            Object node = todo.pop();
            Object from = Ast.get(node, "start");
            if (Ast.isStruct(from) && Ast.has(from, "offset") && (start == null || Ast.intOf(from, "offset") < Ast.intOf(start, "offset"))) {
                start = from;
            }
            Object to = Ast.get(node, "end");
            if (Ast.isStruct(to) && Ast.has(to, "offset") && (end == null || Ast.intOf(to, "offset") > Ast.intOf(end, "offset"))) {
                end = to;
            }
            if (node instanceof Map) {
                for (Map.Entry<String, Object> entry : Ast.map(node).entrySet()) {
                    Object child = entry.getValue();
                    if (!Ast.isPositionKey(entry.getKey()) && (child instanceof Map || child instanceof List)) {
                        todo.push(child);
                    }
                }
            } else {
                for (Object child : children(node)) {
                    todo.push(child);
                }
            }
        }
        Map<String, Object> leaf = new LinkedHashMap<>();
        leaf.put("type", TYPE);
        if (start != null) {
            leaf.put("start", start);
        }
        if (end != null) {
            leaf.put("end", end);
        }
        return leaf;
    }

    /** Whether a node is an expression made of others: what a walker goes through with a list of its own instead of recursing. */
    static boolean isOperator(Object node) {
        return isExpression(node) || Ast.typeOf(node).equals("ConditionalExpression");
    }
}
