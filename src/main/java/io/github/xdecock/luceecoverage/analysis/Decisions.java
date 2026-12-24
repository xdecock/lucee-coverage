package io.github.xdecock.luceecoverage.analysis;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The decisions of a source file (if / else if / else, switch, loops, catch; script and tag forms) and the statement that starts each of
 * their arms: a port of cfml/Decisions.cfc, which stays the reference (see there for what an arm and an offset mean).
 */
public final class Decisions {

    /** One arm: the first statement Lucee logs in it (null: none), exact, and implicit (the else of an if without an else block). */
    public static final class Arm {
        public final String label;
        public final Integer offset;
        public final boolean exact;
        public final boolean implicit;

        Arm(String label, Integer offset, boolean exact, boolean implicit) {
            this.label = label;
            this.offset = offset;
            this.exact = exact;
            this.implicit = implicit;
        }
    }

    /** One decision; {@code offset} is null for an else if (not logged) and for a do-while; {@code parent} is a 1-based index, or 0. */
    public static final class Decision {
        public final String kind;
        public final int line;
        public final Integer offset;
        public final int parent;
        public final List<Arm> arms;

        Decision(String kind, int line, Integer offset, int parent, List<Arm> arms) {
            this.kind = kind;
            this.line = line;
            this.offset = offset;
            this.parent = parent;
            this.arms = arms;
        }
    }

    private final Set<Integer> logged;
    private final ElseIf elseIf;
    private final List<Decision> decisions = new ArrayList<>();
    private boolean exact;

    private Decisions(Set<Integer> logged, ElseIf elseIf) {
        this.logged = logged;
        this.elseIf = elseIf;
    }

    /**
     * @param ast    the (converted) parse of the file
     * @param logged the statement offsets Lucee can log for the file; an arm starts at the first of its statements that is in there
     */
    public static List<Decision> find(Object ast, Set<Integer> logged) {
        return find(ast, logged, null, null);
    }

    /**
     * @param path the file, read to put an else if on the line of its {@code if} (see {@link ElseIf}) when {@code text} is not given;
     *             with neither, an else if is on the line of its test
     * @param text the source as the parser read it (no byte order mark)
     */
    public static List<Decision> find(Object ast, Set<Integer> logged, String path, String text) {
        Decisions finder = new Decisions(logged, new ElseIf(path, text));
        // No ChainLimit here: a closure inside an expression over the limit keeps its decisions, see operators()
        finder.walk(ast);
        return finder.decisions;
    }

    private void walk(Object node) {
        if (node instanceof List) {
            for (Object child : (List<?>) node) {
                walk(child);
            }
            return;
        }
        Map<String, Object> map = Ast.map(node);
        if (map == null) {
            return;
        }
        if (ChainLimit.isOperator(map)) {
            operators(map);
            return;
        }
        String type = Ast.typeOf(map);
        switch (type) {
            case "IfStatement":
                scriptIf(map);
                return;
            case "SwitchStatement":
                scriptSwitch(map);
                break;
            case "ForStatement":
            case "ForOfStatement":
            case "ForInStatement":
            case "WhileStatement":
                add("loop", map, single(arm("body", statements(map, "body"))), 0);
                break;
            case "DoWhileStatement":
                scriptDoWhile(map);
                break;
            case "TryStatement":
                scriptTry(map);
                break;
            case "CFMLTag":
                if (Ast.isTrue(map.get("isBuiltIn"))) {
                    String name = Ast.text(map, "name", "");
                    if (name.equalsIgnoreCase("if")) {
                        tagIf(map);
                        return;
                    } else if (name.equalsIgnoreCase("switch")) {
                        tagSwitch(map);
                    } else if (name.equalsIgnoreCase("loop")) {
                        add("loop", map, single(arm("body", statements(map, "body"))), 0);
                    } else if (name.equalsIgnoreCase("try")) {
                        tagTry(map);
                    }
                }
                break;
            default:
                break;
        }
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            if (!Ast.isPositionKey(entry.getKey())) {
                walk(entry.getValue());
            }
        }
    }

    // What an expression holds, in order, without recursing over the operators (a chain is as deep as it is long).
    private void operators(Object node) {
        Deque<Object> todo = new ArrayDeque<>();
        todo.push(node);
        while (!todo.isEmpty()) {
            Object current = todo.pop();
            if (!ChainLimit.isOperator(current)) {
                walk(current);
                continue;
            }
            List<Object> held = new ArrayList<>();
            for (Map.Entry<String, Object> entry : Ast.map(current).entrySet()) {
                Object value = entry.getValue();
                if (!Ast.isPositionKey(entry.getKey()) && (value instanceof Map || value instanceof List)) {
                    held.add(value);
                }
            }
            for (int i = held.size() - 1; i >= 0; i--) {
                todo.push(held.get(i));
            }
        }
    }

    private static List<Arm> single(Arm arm) {
        List<Arm> arms = new ArrayList<>();
        arms.add(arm);
        return arms;
    }

    // if (a) {...} else if (b) {...} else {...}: the else if is an IfStatement without a position, in "alternate"
    private void scriptIf(Map<String, Object> node) {
        int parent = 0;
        Map<String, Object> current = node;
        while (true) {
            Object alternate = current.get("alternate");
            boolean chained = alternate != null && Ast.isType(alternate, "IfStatement");
            boolean noElse = alternate == null || chained;
            List<Arm> arms = new ArrayList<>();
            arms.add(arm("then", statements(current, "consequent")));
            arms.add(elseArm(noElse ? Collections.<Object>emptyList() : statements(current, "alternate"), noElse));
            int id = add("if", current, arms, parent);
            walk(current.get("test"));
            walk(current.get("consequent"));
            if (!chained) {
                if (alternate != null) {
                    walk(alternate);
                }
                return;
            }
            parent = id;
            current = Ast.map(alternate);
        }
    }

    // The tag form of if: one flat body, the cfelseif and cfelse tags separate the arms
    private void tagIf(Map<String, Object> node) {
        List<List<Object>> parts = new ArrayList<>();
        parts.add(new ArrayList<>());
        List<Map<String, Object>> markers = new ArrayList<>();
        for (Object child : tagBody(node)) {
            if (isBuiltinTag(child, "elseif", "else")) {
                markers.add(Ast.map(child));
                parts.add(new ArrayList<>());
            } else {
                parts.get(parts.size() - 1).add(child);
            }
        }
        boolean hasElse = !markers.isEmpty() && Ast.text(markers.get(markers.size() - 1), "name", "").equalsIgnoreCase("else");
        int conditions = markers.size() - (hasElse ? 1 : 0) + 1;
        int parent = 0;
        for (int i = 1; i <= conditions; i++) {
            boolean last = i == conditions;
            List<Arm> arms = new ArrayList<>();
            arms.add(arm("then", parts.get(i - 1)));
            arms.add(last && hasElse ? arm("else", parts.get(parts.size() - 1)) : elseArm(Collections.<Object>emptyList(), true));
            parent = add("if", i == 1 ? node : markers.get(i - 2), arms, parent);
        }
        walk(node.get("attributes"));
        for (Object child : tagBody(node)) {
            walk(child);
        }
    }

    private void scriptSwitch(Map<String, Object> node) {
        List<Arm> arms = new ArrayList<>();
        for (Object kase : Ast.listOrEmpty(node.get("cases"))) {
            arms.add(arm(Ast.has(kase, "test") ? "case" : "default", statements(kase, "consequent")));
        }
        add("switch", node, arms, 0);
    }

    // The tag form of switch: the cfcase and cfdefaultcase tags are in the body, with whitespace text between them
    private void tagSwitch(Map<String, Object> node) {
        List<Arm> arms = new ArrayList<>();
        for (Object child : tagBody(node)) {
            if (isBuiltinTag(child, "case", "defaultcase")) {
                arms.add(arm(Ast.text(child, "name", "").equalsIgnoreCase("case") ? "case" : "default", tagBody(child)));
            }
        }
        add("switch", node, arms, 0);
    }

    private void scriptTry(Map<String, Object> node) {
        List<Arm> arms = new ArrayList<>();
        for (Object handler : Ast.listOrEmpty(node.get("handlers"))) {
            arms.add(arm("catch", statements(handler, "body")));
        }
        if (!arms.isEmpty()) {
            add("catch", node, arms, 0);
        }
    }

    // The tag form of try: the cfcatch tags are in the body next to the statements that are tried
    private void tagTry(Map<String, Object> node) {
        List<Arm> arms = new ArrayList<>();
        for (Object child : tagBody(node)) {
            if (isBuiltinTag(child, "catch")) {
                arms.add(arm("catch", tagBody(child)));
            }
        }
        if (!arms.isEmpty()) {
            add("catch", node, arms, 0);
        }
    }

    /** do { ... } while (c): no position and no offset; the decision is on the line of the first statement of the body. */
    private void scriptDoWhile(Map<String, Object> node) {
        List<Arm> arms = single(arm("body", statements(node, "body")));
        List<Object> first = statements(node, "body");
        Map<String, Object> position = !first.isEmpty() && Ast.has(first.get(0), "start")
            ? Ast.map(Ast.get(first.get(0), "start")) : Ast.map(Ast.get(node.get("test"), "start"));
        decisions.add(new Decision("loop", Ast.intOf(position, "line"), null, 0, arms));
    }

    /** Appends a decision and returns its (1-based) index. A decision with a parent is an else if: it has no offset of its own. */
    private int add(String kind, Map<String, Object> node, List<Arm> arms, int parent) {
        Map<String, Object> position = Ast.has(node, "start") ? Ast.map(node.get("start")) : Ast.map(Ast.get(node.get("test"), "start"));
        if (position == null) {
            throw new IllegalStateException("a " + kind + " decision has no position");
        }
        int line = Ast.intOf(position, "line");
        if (!Ast.has(node, "start")) {
            // an else if is on the line of its if, which is not the one of its test when the condition starts on the next line
            line = elseIf.line(Ast.intOf(position, "offset"), line);
        }
        decisions.add(new Decision(kind, line, parent == 0 ? Integer.valueOf(Ast.intOf(position, "offset")) : null, parent, arms));
        return decisions.size();
    }

    private Arm arm(String label, List<Object> statements) {
        exact = true;
        Integer offset = firstLogged(statements);
        return new Arm(label, offset, exact, false);
    }

    /** The else of an if: an else block, or (nothing to find) the implicit one. */
    private Arm elseArm(List<Object> statementsOfElse, boolean implicit) {
        return implicit ? new Arm("else", null, true, true) : arm("else", statementsOfElse);
    }

    /** The statements of an arm: the ones of its block, or the single statement of a braceless arm. */
    private static List<Object> statements(Object node, String key) {
        Object body = Ast.get(node, key);
        if (body == null) {
            return Collections.emptyList();
        }
        if (Ast.isType(body, "BlockStatement")) {
            return Ast.listOrEmpty(Ast.get(body, "body"));
        }
        return Collections.singletonList(body);
    }

    private static List<Object> tagBody(Object node) {
        return Ast.has(node, "body") ? Ast.listOrEmpty(Ast.get(Ast.get(node, "body"), "body")) : Collections.emptyList();
    }

    private static boolean isBuiltinTag(Object node, String... names) {
        if (!Ast.isType(node, "CFMLTag") || !Ast.isTrue(Ast.get(node, "isBuiltIn"))) {
            return false;
        }
        String name = Ast.text(node, "name", "");
        for (String candidate : names) {
            if (name.equalsIgnoreCase(candidate)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The offset of the first statement of an arm that Lucee logs. A node may have no position, or none that is logged (a do-while, a
     * declaration): then its own statements are tried.
     */
    private Integer firstLogged(List<Object> nodes) {
        for (Object node : nodes) {
            if (!Ast.isStruct(node)) {
                continue;
            }
            if (Ast.has(node, "start")) {
                int offset = Ast.intOf(Ast.get(node, "start"), "offset");
                if (offset >= 0 && logged.contains(offset)) {
                    return offset;
                }
            }
            for (String key : new String[] {"body", "consequent"}) {
                if (Ast.has(node, key)) {
                    Object inner = Ast.get(node, key);
                    Integer found = firstLogged(Ast.isType(inner, "BlockStatement") ? Ast.listOrEmpty(Ast.get(inner, "body")) : Collections.singletonList(inner));
                    if (found != null) {
                        exact = false;
                        return found;
                    }
                }
            }
        }
        return null;
    }
}
