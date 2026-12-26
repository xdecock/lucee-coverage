package io.github.xdecock.luceecoverage.analysis;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The tree of {@code astFromPath} (the shape {@link Decisions} reads), built from the parse tree of Lucee 5.3 to 7.0.0.295 (a {@code Page} of
 * statements, the classes of {@code lucee.transformer.bytecode} or {@code lucee.transformer}), by reflection: the types are known by their
 * simple names and the children by the names of their fields. Only what the statement decisions need is mapped: the statements, the
 * tags with their bodies and attributes, the functions, and the expressions: the ones that are decisions or that wrap one ({@code and},
 * {@code or}, {@code xor}, {@code eqv}, {@code imp}, a comparison, {@code not}, a ternary, an elvis, a cast, a null or a literal) with the
 * positions and the operands {@link Expressions} reads, and the rest as far as it can hold a statement (a closure) or a position. A
 * construct that is not mapped is a generic node: the analysis of the expressions matches a statement with the jumps of its compiled code,
 * so a decision that is hidden in one is a statement that is left out, never a figure.
 *
 * <p>A tree of a shape this class does not know is not guessed at: the conversion fails with an exception, the caller reports the file as
 * not analysed.
 */
final class LegacyTree {

    // 5.3 to 6.x: lucee.transformer.bytecode.{Statement,Body}; 7.0: lucee.transformer.statement.Statement, lucee.transformer.Body
    private static final String[] STATEMENT = {"lucee.transformer.bytecode.Statement", "lucee.transformer.statement.Statement"};
    private static final String[] BODY = {"lucee.transformer.bytecode.Body", "lucee.transformer.Body"};
    private static final String[] EXPRESSION = {"lucee.transformer.expression.Expression"};
    private static final String[] TAG = {"lucee.transformer.bytecode.statement.tag.Tag", "lucee.transformer.statement.tag.Tag"};
    /** how deep a tree may be before it is taken for a cycle */
    private static final int MAX_DEPTH = 600;
    /** the cfscript tag Lucee wraps a script component in is parsed from "<cfscript>" + source + "</cfscript>": the offsets count its opening tag */
    private static final int SCRIPT_WRAPPER = 10;

    private final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
    private int shift;
    private boolean component;
    private int depth;
    private final Map<Object, Integer> depths = new IdentityHashMap<>(); // see depthOf()

    private LegacyTree() {
    }

    /**
     * @param page         the {@code Page} the compiler of the engine gave for a source
     * @param sourceLength the length of the source in characters: what the script wrapper of a component is told from (see {@link #wrapperShift})
     */
    static Map<String, Object> convert(Object page, int sourceLength) {
        try {
            return new LegacyTree().run(page, sourceLength);
        } catch (IllegalStateException e) {
            throw e;
        } catch (RuntimeException e) { // a field that is not there, a value of another type: a tree of a shape this class does not know
            throw new IllegalStateException("the parse tree is not of a known shape: " + e, e);
        }
    }

    private Map<String, Object> run(Object page, int sourceLength) {
        component = Reflect.field(page, "_comp") != null;
        List<?> statements = statementsOf(page);
        shift = wrapperShift(statements, sourceLength);
        Map<String, Object> root = node("Program");
        root.put("compilerTree", true); // not the tree of astFromPath: where a statement ends is where the compiler numbers its code
        List<Object> body = new ArrayList<>();
        for (Object statement : statements) {
            add(body, statement(statement));
        }
        root.put("body", body);
        return root;
    }

    // ---- helpers

    private static Map<String, Object> node(String type) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("type", type);
        return node;
    }

    private static List<?> statementsOf(Object body) {
        Object statements = Reflect.call(body, "getStatements");
        if (!(statements instanceof List)) {
            throw new IllegalStateException("the statements of a " + Reflect.className(body) + " are not a list");
        }
        return (List<?>) statements;
    }

    private void add(List<Object> into, Object node) {
        if (node != null) {
            into.add(node);
        }
    }

    private static int integer(Object value) {
        if (!(value instanceof Number)) {
            throw new IllegalStateException("a position is not a number");
        }
        return ((Number) value).intValue();
    }

    /**
     * How many characters Lucee counts too far in a file written in script (a component, a .cfs): its page opens with a TagScript, internal,
     * that ends after the source.
     * (A cfscript tag the file holds ends inside it.)
     */
    private int wrapperShift(List<?> statements, int sourceLength) {
        if (statements.isEmpty() || !Reflect.className(statements.get(0)).equals("TagScript")) {
            return 0;
        }
        Object end = Reflect.call(statements.get(0), "getEnd");
        return end != null && integer(Reflect.field(end, "pos")) > sourceLength ? SCRIPT_WRAPPER : 0;
    }

    private Map<String, Object> position(Object position) {
        if (position == null) {
            return null;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("line", integer(Reflect.field(position, "line")));
        map.put("column", integer(Reflect.field(position, "column")));
        map.put("offset", Math.max(0, integer(Reflect.field(position, "pos")) - shift));
        return map;
    }

    /** Puts the start and the end first in the map (where astFromPath has them), when there is a start. */
    private void place(Map<String, Object> node, Object start, Object end) {
        Map<String, Object> from = position(start);
        if (from == null) {
            return;
        }
        Map<String, Object> placed = new LinkedHashMap<>();
        placed.put("start", from);
        Map<String, Object> to = position(end);
        if (to != null) {
            placed.put("end", to);
        }
        placed.putAll(node);
        node.clear();
        node.putAll(placed);
    }

    private void placeOf(Map<String, Object> node, Object object) {
        place(node, Reflect.call(object, "getStart"), Reflect.call(object, "getEnd"));
    }

    // ---- statements

    private Object statement(Object statement) {
        if (statement == null || !seen.add(statement)) {
            return null; // the page holds a component both as a statement and as a field
        }
        if (++depth > MAX_DEPTH) {
            throw new IllegalStateException("the parse tree is nested deeper than " + MAX_DEPTH);
        }
        try {
            return statementOf(statement);
        } finally {
            depth--;
        }
    }

    private Object statementOf(Object s) {
        String name = Reflect.className(s);
        Map<String, Object> n;
        switch (name) {
            case "Condition":
                return condition(s);
            case "While":
                n = node("WhileStatement");
                placeOf(n, s);
                n.put("test", expression(Reflect.field(s, "expr")));
                n.put("body", block(Reflect.field(s, "body")));
                return n;
            case "DoWhile": // the tree of 7.x gives it no start
                n = node("DoWhileStatement");
                n.put("body", block(Reflect.field(s, "body")));
                n.put("test", expression(Reflect.field(s, "expr")));
                return n;
            case "For":
                n = node("ForStatement");
                placeOf(n, s);
                n.put("init", expression(Reflect.field(s, "init")));
                n.put("test", expression(Reflect.field(s, "condition")));
                n.put("update", expression(Reflect.field(s, "update")));
                n.put("body", block(Reflect.field(s, "body")));
                return n;
            case "ForEach":
                n = node("ForOfStatement");
                placeOf(n, s);
                n.put("left", expression(Reflect.field(s, "key")));
                n.put("right", expression(Reflect.field(s, "value")));
                n.put("body", block(Reflect.field(s, "body")));
                return n;
            case "Switch":
                return switchStatement(s);
            case "TryCatchFinally":
                return tryStatement(s);
            case "Return":
                n = node("ReturnStatement");
                placeOf(n, s);
                Object returned = Reflect.field(s, "expr");
                if (returned != null) {
                    n.put("argument", expression(returned));
                }
                return n;
            case "ExpressionAsStatement": // the expression: it has the position of the statement (it keeps its own start when it has one: they are the same)
                Object wrapped = expression(Reflect.field(s, "expr"));
                if (wrapped instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> map = (Map<String, Object>) wrapped;
                    placeOf(map, s);
                }
                return wrapped;
            case "PrintOut":
                n = node("ExpressionStatement");
                placeOf(n, s);
                n.put("expression", expression(Reflect.field(s, "expr")));
                return n;
            default:
                break;
        }
        if (s.getClass().getName().contains(".udf.")) {
            return function(s, "FunctionDeclaration");
        }
        if (name.equals("TagScript") && isEmptyScriptBeforeComponent(s)) {
            return null;
        }
        if (name.equals("TagScript") && wrapsComponent(s)) {
            seen.remove(s);
            return statement(statementsOf(Reflect.field(s, "body")).get(0));
        }
        if (Reflect.isA(s, TAG)) {
            return tag(s);
        }
        if (Reflect.isA(s, BODY)) {
            return block(s);
        }
        return generic(s, name + "Statement");
    }

    /** Lucee 5 to 6.1 wrap a script component in an internal cfscript tag that is not in the source: the component is its only statement. */
    private boolean wrapsComponent(Object script) {
        Object body = Reflect.field(script, "body");
        if (body == null) {
            return false;
        }
        List<?> statements = statementsOf(body);
        if (statements.size() != 1) {
            return false;
        }
        String only = Reflect.className(statements.get(0));
        return only.equals("TagComponent") || only.equals("TagInterface") || only.equals("TagCIObject");
    }

    /** The same wrapper where the component is next to it, not in it (5.3): an empty cfscript that starts at 0, in a page that is a component. */
    private boolean isEmptyScriptBeforeComponent(Object script) {
        Object body = Reflect.field(script, "body");
        Object start = Reflect.call(script, "getStart");
        return component && body != null && statementsOf(body).isEmpty() && start != null && integer(Reflect.field(start, "pos")) == 0;
    }

    private Map<String, Object> block(Object body) {
        Map<String, Object> block = node("BlockStatement");
        List<Object> statements = new ArrayList<>();
        if (body != null) {
            if (Reflect.isA(body, BODY)) {
                for (Object statement : statementsOf(body)) {
                    add(statements, statement(statement));
                }
            } else {
                add(statements, statement(body));
            }
        }
        block.put("body", statements);
        return block;
    }

    /** if / else if / else: the else ifs are IfStatements without a position, chained in "alternate", as astFromPath has them. */
    private Object condition(Object s) {
        List<?> ifs = (List<?>) Reflect.field(s, "ifs");
        Object otherwise = Reflect.field(s, "_else");
        Map<String, Object> first = null;
        Map<String, Object> previous = null;
        for (int i = 0; i < ifs.size(); i++) {
            Object part = ifs.get(i);
            Map<String, Object> n = node("IfStatement");
            if (i == 0) {
                placeOf(n, s);
            }
            n.put("test", expression(Reflect.field(part, "condition")));
            n.put("consequent", block(Reflect.field(part, "body")));
            if (previous != null) {
                previous.put("alternate", n);
            } else {
                first = n;
            }
            previous = n;
        }
        if (otherwise != null && previous != null) {
            previous.put("alternate", block(Reflect.field(otherwise, "body")));
        }
        return first;
    }

    /** The cases in the order they are written: a default in the middle stays there (the engine keeps it apart). */
    private Object switchStatement(Object s) {
        Map<String, Object> n = node("SwitchStatement");
        placeOf(n, s);
        n.put("discriminant", expression(Reflect.field(s, "expr")));
        List<Object[]> keyed = new ArrayList<>();
        for (Object kase : (List<?>) Reflect.field(s, "cases")) {
            Map<String, Object> c = node("SwitchCase");
            c.put("test", expression(Reflect.field(kase, "expression")));
            c.put("consequent", block(Reflect.field(kase, "body")));
            Object where = Reflect.field(kase, "startPos");
            if (where == null && Reflect.field(kase, "expression") != null) {
                where = Reflect.call(Reflect.field(kase, "expression"), "getStart");
            }
            keyed.add(new Object[] {where == null ? Integer.MAX_VALUE : integer(Reflect.field(where, "pos")), c});
        }
        Object defaultCase = Reflect.field(s, "defaultCase");
        if (defaultCase != null) {
            Map<String, Object> c = node("SwitchCase");
            c.put("test", null);
            c.put("consequent", block(defaultCase));
            int at = Integer.MAX_VALUE;
            for (Object inner : statementsOf(defaultCase)) {
                Object start = Reflect.call(inner, "getStart");
                if (start != null) {
                    at = integer(Reflect.field(start, "pos"));
                    break;
                }
            }
            keyed.add(new Object[] {at, c});
        }
        Collections.sort(keyed, new Comparator<Object[]>() {
            @Override
            public int compare(Object[] a, Object[] b) {
                return Integer.compare((Integer) a[0], (Integer) b[0]);
            }
        });
        List<Object> cases = new ArrayList<>();
        for (Object[] one : keyed) {
            cases.add(one[1]);
        }
        n.put("cases", cases);
        return n;
    }

    private Object tryStatement(Object s) {
        Map<String, Object> n = node("TryStatement");
        placeOf(n, s);
        n.put("body", block(Reflect.field(s, "tryBody")));
        List<Object> handlers = new ArrayList<>();
        for (Object c : (List<?>) Reflect.field(s, "catches")) {
            Map<String, Object> handler = node("CatchClause");
            Object type = Reflect.field(c, "type");
            String typeName = type != null && Reflect.className(type).equals("LitStringImpl") ? String.valueOf(Reflect.field(type, "str")) : "any";
            Map<String, Object> param = node(typeName.isEmpty() ? "any" : typeName);
            Object name = expression(Reflect.field(c, "name"));
            if (name instanceof Map && !((Map<?, ?>) name).containsKey("start")) { // the name is a literal without a position: the catch has one
                @SuppressWarnings("unchecked")
                Map<String, Object> named = (Map<String, Object>) name;
                place(named, Reflect.field(c, "line"), null);
            }
            param.put("name", name);
            handler.put("param", param);
            handler.put("body", block(Reflect.field(c, "body")));
            handlers.add(handler);
        }
        n.put("handlers", handlers);
        Object finalizer = Reflect.field(s, "finallyBody");
        if (finalizer != null) {
            n.put("finalizer", block(finalizer));
        }
        return n;
    }

    private Object function(Object s, String type) {
        Map<String, Object> n = node(type);
        placeOf(n, s);
        n.put("name", expression(Reflect.field(s, "name")));
        n.put("body", block(Reflect.field(s, "body")));
        return n;
    }

    private Object tag(Object tag) {
        Map<String, Object> n = node("CFMLTag");
        placeOf(n, tag);
        Object library = Reflect.call(tag, "getTagLibTag");
        String fullName = String.valueOf(Reflect.call(tag, "getFullname"));
        String name = library != null ? String.valueOf(Reflect.call(library, "getName")) : fullName;
        n.put("isBuiltIn", library != null);
        n.put("name", name);
        n.put("fullname", fullName);
        List<Object> attributes = new ArrayList<>();
        Object found = Reflect.call(tag, "getAttributes");
        if (!(found instanceof Map)) {
            throw new IllegalStateException("the attributes of a tag are not a map");
        }
        for (Object attribute : ((Map<?, ?>) found).values()) {
            Map<String, Object> a = node("Attribute");
            String attributeName = String.valueOf(Reflect.call(attribute, "getName"));
            a.put("name", attributeName);
            Object value = Reflect.call(attribute, "getValue");
            if (name.equals("loop") && attributeName.equalsIgnoreCase("condition")) {
                // 5.x parses the string of a cfloop condition into an expression whose positions are relative to the string; 7.x keeps the string
                a.put("value", conditionText(tag, value));
            } else {
                a.put("value", expression(value));
            }
            attributes.add(a);
        }
        n.put("attributes", attributes);
        Object body = Reflect.has(tag, "getRealBody") ? Reflect.call(tag, "getRealBody") : Reflect.call(tag, "getBody"); // cfthread keeps its statements in the real body
        if (body != null) {
            n.put("body", block(body));
        }
        return n;
    }

    /**
     * The condition string of a cfloop. 5.x parses it into an expression whose positions are relative to the string, so there is no text and
     * no usable line: the node has the line of the tag and {@code hasBranch} says whether what was parsed holds a logical operator or a
     * ternary ({@link StringExpressions} lists such a condition as a string expression). A condition that is still a string is kept as it is.
     */
    private Map<String, Object> conditionText(Object tag, Object value) {
        Map<String, Object> text = node("StringLiteral");
        if (Reflect.className(value).equals("LitStringImpl")) {
            placeOf(text, value);
            text.put("value", Reflect.field(value, "str"));
        } else {
            placeOf(text, tag);
            text.put("value", "");
            text.put("hasBranch", holdsBranch(expression(value)));
        }
        return text;
    }

    private static boolean holdsBranch(Object node) {
        if (node instanceof List) {
            for (Object item : (List<?>) node) {
                if (holdsBranch(item)) {
                    return true;
                }
            }
        } else if (node instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) node;
            Object type = map.get("type");
            Object op = map.get("operator");
            if ("ConditionalExpression".equals(type) || ("BinaryExpression".equals(type) && ("AND".equals(op) || "OR".equals(op) || "ELVIS".equals(op)))) {
                return true;
            }
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!"start".equals(entry.getKey()) && !"end".equals(entry.getKey()) && holdsBranch(entry.getValue())) {
                    return true;
                }
            }
        }
        return false;
    }

    // ---- expressions: the decisions, what wraps them, what can hold a statement (a closure in an argument) or a position

    private Object expression(Object e) {
        if (e == null) {
            return null;
        }
        if (++depth > MAX_DEPTH) {
            throw new IllegalStateException("the parse tree is nested deeper than " + MAX_DEPTH);
        }
        try {
            return expressionOf(e);
        } finally {
            depth--;
        }
    }

    private Object expressionOf(Object e) {
        String name = Reflect.className(e);
        Map<String, Object> n;
        switch (name) {
            case "LitStringImpl":
                n = node("StringLiteral");
                placeOf(n, e);
                n.put("value", Reflect.field(e, "str"));
                return n;
            case "ClosureAsExpression":
            case "FunctionAsExpression":
                Object function = Reflect.field(e, "closure");
                if (function == null) {
                    function = Reflect.field(e, "function");
                }
                return function(function == null ? e : function, "FunctionExpression");
            case "VariableImpl":
                return variable(e);
            case "VariableRef":
                return expression(Reflect.field(e, "variable"));
            default:
                break;
        }
        if (isLogical(name) && depthOf(e) > ChainLimit.MAX_CHAIN_OPERATORS) {
            return tooLong(e); // converting it would recurse through all of it
        }
        Object operator = operator(name, e);
        if (operator != null) {
            return operator;
        }
        if (Reflect.isA(e, STATEMENT)) {
            return statement(e);
        }
        return generic(e, "Unmapped" + name);
    }

    // the operations of lucee.transformer.bytecode.op (the same classes and fields from 5.3 to 7.0.0.295), by their OpBool.operation
    private static final String[] BOOLEAN_OPERATORS = {"AND", "OR", "XOR", "EQV", "IMP"};

    /** A comparison, by the number of its OpDecision: only that it is one matters to the analysis (a comparison has a jump of its own). */
    private static String comparison(int op) {
        switch (op) {
            case 1: return "LT";
            case 2: return "LTE";
            case 3: return "GTE";
            case 4: return "GT";
            case 5: return "EQ";
            case 6: return "NEQ";
            case 1000: return "CT";
            case 1001: return "NCT";
            case 1002: return "EEQ";
            case 1003: return "NEEQ";
            default: return "COMPARE";
        }
    }

    // ---- an expression over ChainLimit: told from the engine's objects, without recursion ----

    private static boolean isLogical(String name) {
        return name.equals("OpBool") || name.equals("OpElvis") || name.equals("OpContional");
    }

    private static List<Object> operands(Object e) {
        String name = Reflect.className(e);
        String[] fields;
        if (name.equals("OpBool") || name.equals("OpElvis") || name.equals("OpDecision")) {
            fields = new String[] {"left", "right"};
        } else if (name.equals("OpContional")) {
            fields = new String[] {"cont", "left", "right"};
        } else if (name.equals("Assign")) {
            fields = new String[] {"value"};
        } else if (name.equals("OpNegate") || name.startsWith("Cast")) {
            fields = new String[] {"expr"};
        } else {
            return Collections.emptyList();
        }
        List<Object> found = new ArrayList<>(3);
        for (String field : fields) {
            Object operand = Reflect.field(e, field);
            if (operand != null) {
                found.add(operand);
            }
        }
        return found;
    }

    /** The logical operators on the deepest path from an expression down, as {@link ChainLimit} counts them. */
    private int depthOf(Object expression) {
        Deque<Object> todo = new ArrayDeque<>();
        todo.push(expression);
        while (!todo.isEmpty()) {
            Object e = todo.peek();
            boolean ready = true;
            int deepest = 0;
            for (Object operand : operands(e)) {
                Integer depth = depths.get(operand);
                if (depth == null) {
                    todo.push(operand);
                    ready = false;
                } else {
                    deepest = Math.max(deepest, depth);
                }
            }
            if (ready) {
                todo.pop();
                depths.put(e, deepest + (isLogical(Reflect.className(e)) ? 1 : 0));
            }
        }
        return depths.get(expression);
    }

    // The expression is left out, but not the closures in it: their statements have their decisions, as in Decisions.operators(). Each operand that holds one
    // is kept under the node, in the order of the source; the walkers of the expressions do not go into a ChainTooLong.
    private Map<String, Object> tooLong(Object expression) {
        Object start = null;
        Object end = null;
        List<Object> held = new ArrayList<>();
        Deque<Object> todo = new ArrayDeque<>();
        todo.push(expression);
        while (!todo.isEmpty()) {
            Object e = todo.pop();
            if (Reflect.has(e, "getStart") && Reflect.has(e, "getEnd")) {
                Object from = Reflect.call(e, "getStart");
                if (from != null && (start == null || integer(Reflect.field(from, "pos")) < integer(Reflect.field(start, "pos")))) {
                    start = from;
                }
                Object to = Reflect.call(e, "getEnd");
                if (to != null && (end == null || integer(Reflect.field(to, "pos")) > integer(Reflect.field(end, "pos")))) {
                    end = to;
                }
            }
            List<Object> operands = operands(e);
            if (operands.isEmpty()) {
                Object converted = expression(e);
                if (holdsFunction(converted)) {
                    held.add(converted);
                }
            }
            for (int i = operands.size() - 1; i >= 0; i--) { // popped from the first
                todo.push(operands.get(i));
            }
        }
        Map<String, Object> n = node(ChainLimit.TYPE);
        place(n, start, end);
        if (!held.isEmpty()) {
            n.put("held", held);
        }
        return n;
    }

    private static boolean holdsFunction(Object converted) {
        Deque<Object> todo = new ArrayDeque<>();
        todo.push(converted);
        while (!todo.isEmpty()) {
            Object node = todo.pop();
            String type = Ast.typeOf(node);
            if ("FunctionExpression".equals(type) || "FunctionDeclaration".equals(type)) {
                return true;
            }
            Iterable<?> values = node instanceof List ? (List<?>) node : node instanceof Map ? ((Map<?, ?>) node).values() : Collections.emptyList();
            for (Object value : values) {
                if (value instanceof Map || value instanceof List) {
                    todo.push(value);
                }
            }
        }
        return false;
    }

    private Map<String, Object> binary(Object e, String operator, Object left, Object right) {
        Map<String, Object> n = node("BinaryExpression");
        placeOf(n, e);
        n.put("operator", operator);
        n.put("left", expression(left));
        n.put("right", expression(right));
        return n;
    }

    /** The expressions the analysis of the branches reads; null for any other. */
    private Map<String, Object> operator(String name, Object e) {
        Map<String, Object> n;
        switch (name) {
            case "OpBool":
                int operation = integer(Reflect.field(e, "operation"));
                if (operation < 0 || operation >= BOOLEAN_OPERATORS.length) {
                    throw new IllegalStateException("an unknown logical operation: " + operation);
                }
                return binary(e, BOOLEAN_OPERATORS[operation], Reflect.field(e, "left"), Reflect.field(e, "right"));
            case "OpDecision":
                return binary(e, comparison(integer(Reflect.field(e, "op"))), Reflect.field(e, "left"), Reflect.field(e, "right"));
            case "OpElvis":
                return binary(e, "ELVIS", Reflect.field(e, "left"), Reflect.field(e, "right"));
            case "OpContional": // (sic) the engine's name
                n = node("ConditionalExpression");
                placeOf(n, e);
                n.put("test", expression(Reflect.field(e, "cont")));
                n.put("consequent", expression(Reflect.field(e, "left")));
                n.put("alternate", expression(Reflect.field(e, "right")));
                return n;
            case "OpNegate":
                n = node("UnaryExpression");
                placeOf(n, e);
                n.put("operator", "NOT");
                n.put("argument", expression(Reflect.field(e, "expr")));
                return n;
            case "CastBoolean":
            case "CastDouble":
            case "CastString":
            case "CastInt":
            case "CastFloat":
            case "CastNumber":
            case "CastOther":
                n = node("CastExpression");
                placeOf(n, e);
                n.put("argument", expression(Reflect.field(e, "expr")));
                return n;
            case "LitDoubleImpl":
            case "LitIntegerImpl":
            case "LitLongImpl":
            case "LitFloatImpl":
            case "LitNumberImpl":
                n = node("NumberLiteral");
                placeOf(n, e);
                return n;
            case "LitBooleanImpl":
                n = node("BooleanLiteral");
                placeOf(n, e);
                n.put("value", Reflect.field(e, "b"));
                return n;
            case "Null":
            case "NullConstant":
                n = node("NullLiteral");
                placeOf(n, e);
                return n;
            case "Assign":
                n = node("AssignmentExpression");
                placeOf(n, e);
                n.put("operator", "ASSIGN");
                n.put("left", expression(Reflect.field(e, "variable")));
                n.put("right", expression(Reflect.field(e, "value")));
                return n;
            case "Identifier":
                n = node("Identifier");
                placeOf(n, e);
                n.put("name", Reflect.field(e, "str"));
                return n;
            default:
                return null;
        }
    }

    /** A variable with its members: the arguments of its calls are what can hold more (a closure). */
    private Object variable(Object variable) {
        Map<String, Object> n = node("MemberExpression");
        placeOf(n, variable);
        List<Object> arguments = new ArrayList<>();
        boolean called = false;
        Object members = Reflect.field(variable, "members");
        if (members instanceof List) {
            for (Object member : (List<?>) members) {
                Object args = Reflect.field(member, "arguments");
                if (args != null && args.getClass().isArray()) {
                    called = true;
                    for (Object arg : (Object[]) args) {
                        Object raw = Reflect.field(arg, "raw");
                        add(arguments, expression(raw != null ? raw : arg));
                    }
                } else if (Reflect.className(member).equals("DataMemberImpl")) {
                    Object name = Reflect.field(member, "name");
                    if (name != null && !Reflect.className(name).equals("LitStringImpl") && !Reflect.className(name).equals("Identifier")) {
                        add(arguments, expression(name));
                    }
                }
            }
        }
        if (!arguments.isEmpty()) {
            n.put("arguments", arguments);
        }
        // there is no object chain down to a name, as astFromPath has: whether nothing is called is said here
        n.put("plain", !called);
        return n;
    }

    /** Anything not mapped: its position when it has one, and what it holds that is an expression or a statement, or a list of them. */
    private Object generic(Object object, String type) {
        Map<String, Object> n = node(type);
        if (Reflect.has(object, "getStart") && Reflect.has(object, "getEnd")) {
            try {
                placeOf(n, object);
            } catch (IllegalStateException e) {
                // a position that is not one: the object has none
            }
        }
        for (Field field : Reflect.fields(object)) {
            String key = field.getName();
            if (key.equals("parent") || key.equals("factory") || key.startsWith("this$") || key.equals("start") || key.equals("end")
                || key.equals("last") || key.equals("tagLibTag")) {
                continue;
            }
            Object value;
            try {
                field.setAccessible(true);
                value = field.get(object);
            } catch (IllegalAccessException | RuntimeException e) {
                continue;
            }
            if (value == null) {
                continue;
            }
            if (isNode(value)) {
                add(n, key, child(value));
            } else if (value instanceof List || value instanceof Object[]) {
                List<?> items = value instanceof List ? (List<?>) value : java.util.Arrays.asList((Object[]) value);
                List<Object> list = new ArrayList<>();
                for (Object item : items) {
                    if (isNode(item)) {
                        add(list, child(item));
                    }
                }
                if (!list.isEmpty()) {
                    n.put(key, list);
                }
            }
        }
        return n;
    }

    private static boolean isNode(Object value) {
        return Reflect.isA(value, EXPRESSION) || Reflect.isA(value, STATEMENT);
    }

    private Object child(Object value) {
        return Reflect.isA(value, STATEMENT) && !Reflect.isA(value, EXPRESSION) ? statement(value) : expression(value);
    }

    private static void add(Map<String, Object> into, String key, Object value) {
        if (value != null) {
            into.put(key, value);
        }
    }
}
