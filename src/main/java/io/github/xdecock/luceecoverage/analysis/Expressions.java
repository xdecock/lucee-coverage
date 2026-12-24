package io.github.xdecock.luceecoverage.analysis;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * The branches inside an expression (the test of a ternary, each operand of AND / OR, the left side of an Elvis operator), matched to the
 * conditional jumps the agent counts in the compiled page: a port of cfml/Expressions.cfc, which stays the reference (the model of
 * the jumps, V(x) and T(x), is described there). {@link #find} compiles the AST "in the head" into the jumps expected in each statement,
 * {@link #count} matches them with the jumps of the class. One instance for one file.
 */
public final class Expressions {

    private static final List<String> COMPARE = Arrays.asList("EQ", "NEQ", "LT", "LTE", "GT", "GTE", "LE", "GE", "EQV", "NEV", "CT", "NCT", "IS", "ISNOT", "LESS_THAN", "GREATER_THAN");
    private static final Pattern STATEMENT_TYPE = Pattern.compile("(Statement|Declaration)$");
    private static final Pattern FUNCTION_TYPE = Pattern.compile("^(Function|ArrowFunction|Closure|Lambda)");

    /** A part of the source a decision tells about, with which count of the decision it is evaluated as. */
    static final class Part {
        String hits;
        Spans.Span span; // null: could not be closed

        Part(String hits, Spans.Span span) {
            this.hits = hits;
            this.span = span;
        }
    }

    /** A jump expected in a statement; role is "skip" for a jump that is not a decision of the source. */
    static final class Event {
        String role;
        String kind;
        String label;
        int line;
        int reportLine;
        int statement; // the id while walking, 0 outside a statement
        List<Part> parts;
        int method; // the method of its own it is compiled in (see visitElvis()), 0 when it is compiled where it stands
        Spans.Span condition; // the whole expression (an and, an or, a ternary, an elvis); null when it has no usable range
    }

    /** The first and last line of a statement. */
    public static final class Range {
        int first;
        int last;

        Range(int first, int last) {
            this.first = first;
            this.last = last;
        }
    }

    /** What {@link #find} gives: the expected jumps of each statement ("first:last"), and the ranges. */
    public static final class Expected {
        // in the order Lucee 6.0 and later lists them: those of a ?: compiled in a method of its own after the others
        final Map<String, List<Event>> events = new LinkedHashMap<>();
        // in the order of the code (Lucee 5), only for the statements where that differs
        final Map<String, List<Event>> inline = new HashMap<>();
        final Map<String, Range> ranges = new LinkedHashMap<>();
    }

    /** What {@link #count} gives: decisions (the shape of {@link Branches.Counted} plus spans) and the statements that did not match. */
    public static final class Counted {
        public final List<Map<String, Object>> decisions = new ArrayList<>();
        public final List<Map<String, Object>> unmeasured = new ArrayList<>();
    }

    private static final String TOO_LONG = "too-long"; // the role of the event of an expression over ChainLimit

    private int statementLine;
    private int statementId;
    private int statementCount;
    private int tryDepth;
    private int hoisted; // how many methods of their own have been opened
    private final Map<Integer, Range> ranges = new LinkedHashMap<>();
    private final List<int[]> noise = new ArrayList<>(); // {line, count, how many events were recorded before it}
    private final String sourcePath;
    /** the tree is the one of the compiler of Lucee 5.3 to 7.0.0.295 ({@link LegacyTree}): what it ends a statement at is what its compiled code is numbered with */
    private boolean compilerTree;
    private final ElseIf elseIf;
    private Spans spans;
    private String sourceText; // when given, the file is not read
    private final Map<Object, int[]> extents = new java.util.IdentityHashMap<>();

    private Expressions(String sourcePath, String sourceText) {
        this.sourcePath = sourcePath;
        this.sourceText = sourceText;
        this.elseIf = new ElseIf(sourcePath, sourceText);
    }

    /**
     * @param ast        the (converted) parse of the file
     * @param sourcePath the file, read for the text under the spans (null when {@code sourceText} is given)
     */
    public static Expected find(Object ast, String sourcePath, String sourceText) {
        return new Expressions(sourcePath, sourceText).run(ast);
    }

    private Expected run(Object ast) {
        ChainLimit.apply(ast);
        compilerTree = Ast.isTrue(Ast.get(ast, "compilerTree"));
        List<Event> events = new ArrayList<>();
        walk(ast, events, false, false);
        // Statements are known by an id while walking; two with the same lines are one (a function and its statements on one line).
        Map<Integer, String> finalKey = new HashMap<>();
        Expected expected = new Expected();
        for (Map.Entry<Integer, Range> entry : ranges.entrySet()) {
            Range range = entry.getValue();
            String key = range.first + ":" + range.last;
            finalKey.put(entry.getKey(), key);
            expected.ranges.put(key, new Range(range.first, range.last));
        }
        // The jumps of a ?: that Lucee compiles in a method of its own (see visitElvis()) come after all those of the statement, the try's
        // included, one method after the other: the outer ?: of two nested ones first. Lucee 5 compiles them where they stand: count()
        // takes the order of the code, unless the jumps are from such a method.
        Map<String, Map<Integer, List<Event>>> methods = new LinkedHashMap<>();
        // The jumps Lucee adds around a try are at lines: the statement that has the line gets them (the same rule that gives it the jumps
        // of the page, so that both agree whatever the lines of a statement are), where the try is in the order of the code: after the
        // events recorded before them, before those of what follows on the same line.
        Map<Integer, String> owner = ownersOf(expected.ranges);
        int next = 0;
        for (int index = 0; index <= events.size(); index++) {
            while (next < noise.size() && noise.get(next)[2] <= index) {
                int[] n = noise.get(next++);
                String key = owner.get(n[0]);
                if (key == null) {
                    continue;
                }
                List<Event> list = expected.events.computeIfAbsent(key, k -> new ArrayList<>());
                List<Event> inOrder = expected.inline.computeIfAbsent(key, k -> new ArrayList<>());
                for (int i = 1; i <= n[1]; i++) {
                    Event skip = new Event();
                    skip.role = "skip";
                    skip.kind = "try";
                    skip.label = "";
                    skip.line = n[0];
                    skip.reportLine = n[0];
                    list.add(skip);
                    inOrder.add(skip);
                }
            }
            if (index == events.size()) {
                break;
            }
            Event event = events.get(index);
            String key = finalKey.get(event.statement);
            if (key == null) {
                throw new IllegalStateException("a jump is expected outside any statement");
            }
            List<Event> list = expected.events.computeIfAbsent(key, k -> new ArrayList<>());
            expected.inline.computeIfAbsent(key, k -> new ArrayList<>()).add(event);
            if (event.method != 0) {
                methods.computeIfAbsent(key, k -> new TreeMap<>()).computeIfAbsent(event.method, k -> new ArrayList<>()).add(event);
            } else {
                list.add(event);
            }
        }
        for (Map.Entry<String, Map<Integer, List<Event>>> entry : methods.entrySet()) {
            for (List<Event> method : entry.getValue().values()) {
                expected.events.get(entry.getKey()).addAll(method);
            }
        }
        expected.inline.keySet().retainAll(methods.keySet());
        return expected;
    }

    // line -> the innermost statement that holds it: the one that starts last, then the smallest.
    private static Map<Integer, String> ownersOf(Map<String, Range> all) {
        return ownersOf(all, null);
    }

    // With the events of the statements: a line that a statement holds jumps on (its own construct is on it) is owned by the innermost one
    // that does, not by a statement that starts on the same line and has none: in `if ( a && b ) { return x; }` the return is the innermost
    // statement of the line, and the jumps are the condition's.
    private static Map<Integer, String> ownersOf(Map<String, Range> all, Map<String, List<Event>> events) {
        Map<Integer, String> owner = new HashMap<>();
        if (all.isEmpty()) {
            return owner;
        }
        List<String> keys = new ArrayList<>(all.keySet());
        keys.sort(Comparator.<String>comparingInt(k -> all.get(k).first)
            .thenComparingInt(k -> -(all.get(k).last - all.get(k).first)));
        List<String> stack = new ArrayList<>();
        int next = 0;
        int last = 0;
        for (String key : keys) {
            last = Math.max(last, all.get(key).last);
        }
        for (int line = all.get(keys.get(0)).first; line <= last; line++) {
            while (next < keys.size() && all.get(keys.get(next)).first <= line) {
                stack.add(keys.get(next));
                next++;
            }
            while (!stack.isEmpty() && all.get(stack.get(stack.size() - 1)).last < line) {
                stack.remove(stack.size() - 1);
            }
            if (!stack.isEmpty()) {
                String chosen = stack.get(stack.size() - 1);
                if (events != null) {
                    for (int i = stack.size() - 1; i >= 0; i--) {
                        if (hasEventOn(events.get(stack.get(i)), line)) {
                            chosen = stack.get(i);
                            break;
                        }
                    }
                }
                owner.put(line, chosen);
            }
        }
        return owner;
    }

    private static boolean hasEventOn(List<Event> list, int line) {
        if (list != null) {
            for (Event event : list) {
                if (event.line == line) {
                    return true;
                }
            }
        }
        return false;
    }

    // ---- matching the jumps of the page ----

    /**
     * Jumps are matched with the expectations of the statement they are in (the innermost statement whose lines contain the jump's line).
     *
     * @param jumps maps with line, opcode, fall, taken, in code order (Coverage.jumps)
     */
    public static Counted count(Expected expected, List<Map<String, Object>> jumps) {
        Map<Integer, String> owner = ownersOf(expected.ranges, expected.events);
        Map<String, List<Map<String, Object>>> actual = new HashMap<>();
        for (Map<String, Object> jump : jumps) {
            String key = owner.get(((Number) jump.get("line")).intValue());
            if (key != null) {
                actual.computeIfAbsent(key, k -> new ArrayList<>()).add(jump);
            }
        }
        Counted counted = new Counted();
        List<String> keys = new ArrayList<>(expected.events.keySet());
        keys.sort(Comparator.comparingInt(Expressions::firstLine));
        List<Integer> tooLong = new ArrayList<>(); // the lines where an expression over the limit starts
        for (List<Event> list : expected.events.values()) {
            for (Event event : list) {
                if (event.role.equals(TOO_LONG)) {
                    tooLong.add(event.line);
                }
            }
        }
        for (String key : keys) {
            List<Event> want = expected.events.get(key);
            List<Map<String, Object>> got = actual.containsKey(key) ? actual.get(key) : Collections.<Map<String, Object>>emptyList();
            // Lucee 6.0 and later names the method of such a ?: el…: without one, the jumps are in the order of the code
            if (expected.inline.containsKey(key)
                && got.stream().noneMatch(jump -> String.valueOf(jump.get("method")).regionMatches(true, 0, "el", 0, 2))) {
                want = expected.inline.get(key);
            }
            boolean decides = false;
            for (Event event : want) {
                decides = decides || !event.role.equals("skip");
            }
            if (!decides) {
                continue;
            }
            if (want.stream().anyMatch(event -> event.role.equals(TOO_LONG))) {
                counted.unmeasured.add(tooLong(unmeasured(firstLine(key), want.size(), got.size())));
                continue;
            }
            // A null literal is a jump only with full null support (a setting of the application, not visible from the source):
            // the statement matches with or without them
            if (want.size() != got.size()) {
                List<Event> withoutNull = new ArrayList<>();
                for (Event event : want) {
                    if (!event.kind.equals("null")) {
                        withoutNull.add(event);
                    }
                }
                if (withoutNull.size() == got.size()) {
                    want = withoutNull;
                }
            }
            if (want.size() != got.size()) {
                Map<String, Object> left = unmeasured(firstLine(key), want.size(), got.size());
                // a statement on the lines of an expression over the limit can have been given its jumps
                Range range = expected.ranges.get(key);
                counted.unmeasured.add(tooLong.stream().anyMatch(line -> line >= range.first && line <= range.last) ? tooLong(left) : left);
                continue;
            }
            List<Map<String, Object>> found = new ArrayList<>();
            boolean failed = false;
            for (int i = 0; i < want.size(); i++) {
                if (!want.get(i).role.equals("skip")) {
                    Map<String, Object> decision = decide(want.get(i), got.get(i), want.get(i).reportLine);
                    if (decision == null) {
                        found.clear();
                        counted.unmeasured.add(unmeasured(firstLine(key), want.size(), got.size()));
                        failed = true;
                        break;
                    }
                    found.add(decision);
                }
            }
            if (!failed) {
                counted.decisions.addAll(found);
            }
        }
        return counted;
    }

    private static int firstLine(String key) {
        return Integer.parseInt(key.substring(0, key.indexOf(':')));
    }

    private static Map<String, Object> unmeasured(int line, int expected, int actual) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("line", line);
        m.put("expected", expected);
        m.put("actual", actual);
        return m;
    }

    private static Map<String, Object> tooLong(Map<String, Object> unmeasured) {
        unmeasured.put("reason", ChainLimit.REASON);
        return unmeasured;
    }

    // ---- the counts of a jump ----

    // a ternary whose alternate is the consequent: the same position (it cannot be for two nodes of a source), see LDEV-5977
    static boolean duplicatedAlternate(Map<String, Object> ternary) {
        Object consequent = ternary.get("consequent");
        Object alternate = ternary.get("alternate");
        if (!Ast.isStruct(consequent) || !Ast.isStruct(alternate) || !Ast.has(consequent, "start") || !Ast.has(alternate, "start")) {
            return false;
        }
        Object a = Ast.get(consequent, "start");
        Object b = Ast.get(alternate, "start");
        return Ast.isStruct(a) && Ast.isStruct(b) && Ast.has(a, "offset") && Ast.has(b, "offset") && Ast.intOf(a, "offset") == Ast.intOf(b, "offset");
    }

    private static Map<String, Object> decide(Event event, Map<String, Object> jump, int line) {
        if (event.role.equals("poison")) {
            return null; // a jump that cannot be matched with the source: the statement is left out
        }
        int opcode = ((Number) jump.get("opcode")).intValue();
        long fall = ((Number) jump.get("fall")).longValue();
        long taken = ((Number) jump.get("taken")).longValue();
        String firstLabel;
        long firstHits;
        String secondLabel;
        long secondHits;
        if (event.role.equals("elvis")) {
            // the left side was there (not null) or not: IFNULL jumps when it is null, IFNONNULL when it is not, and Lucee 5.3 tests
            // a boolean (IFEQ) that is false for "null": the fall-through is "there" for all three
            if (opcode == 198) {
                firstLabel = "left"; firstHits = fall; secondLabel = "right"; secondHits = taken;
            } else if (opcode == 199) {
                firstLabel = "left"; firstHits = taken; secondLabel = "right"; secondHits = fall;
            } else if (opcode == 153) {
                firstLabel = "left"; firstHits = fall; secondLabel = "right"; secondHits = taken;
            } else {
                return null;
            }
        } else {
            // the value of a boolean was tested: IFEQ jumps when it is false, IFNE when it is true
            if (opcode != 153 && opcode != 154) {
                return null;
            }
            long whenTrue = opcode == 153 ? fall : taken;
            long whenFalse = opcode == 153 ? taken : fall;
            if (event.role.equals("ternary")) {
                firstLabel = "then"; firstHits = whenTrue; secondLabel = "else"; secondHits = whenFalse;
            } else {
                firstLabel = event.label + " true"; firstHits = whenTrue; secondLabel = event.label + " false"; secondHits = whenFalse;
            }
        }
        int covered = (firstHits > 0 ? 1 : 0) + (secondHits > 0 ? 1 : 0);
        List<Object> arms = new ArrayList<>();
        arms.add(arm(firstLabel, firstHits));
        arms.add(arm(secondLabel, secondHits));
        // The parts of the source this decision tells about, with how often each was evaluated.
        Map<String, Long> hits = new HashMap<>();
        hits.put("reached", fall + taken);
        hits.put("first", firstHits);
        hits.put("second", secondHits);
        List<Object> spans = new ArrayList<>();
        if (event.parts != null) {
            for (Part part : event.parts) {
                if (part.span != null) {
                    Map<String, Object> s = new LinkedHashMap<>();
                    s.put("from", Spans.toMap(part.span.from));
                    s.put("to", Spans.toMap(part.span.to));
                    s.put("hits", hits.get(part.hits));
                    // the arm this part is evaluated for: the then / else result of a ternary, the right side of ?:. The part that is tested
                    // (an operand of && / ||, the left side of ?:) is evaluated whatever the outcome: it belongs to no arm, there is no key.
                    if (part.hits.equals("first")) {
                        s.put("arm", firstLabel);
                    } else if (part.hits.equals("second")) {
                        s.put("arm", secondLabel);
                    }
                    spans.add(s);
                }
            }
        }
        Map<String, Object> decision = new LinkedHashMap<>();
        decision.put("kind", event.kind);
        decision.put("line", line);
        decision.put("reached", fall + taken);
        decision.put("arms", arms);
        decision.put("covered", covered);
        decision.put("total", 2);
        if (event.condition != null) {
            decision.put("condition", Spans.toMap(event.condition));
        }
        decision.put("spans", spans);
        return decision;
    }

    private static Map<String, Object> arm(String label, long hits) {
        Map<String, Object> arm = new LinkedHashMap<>();
        arm.put("label", label);
        arm.put("hits", hits);
        arm.put("measurable", true);
        arm.put("exact", true);
        return arm;
    }

    // ---- compiling the AST in the head ----

    private Event event(String role, String kind, Object node, String label) {
        Event event = new Event();
        event.role = role;
        event.kind = kind;
        event.line = Ast.lineOf(node);
        event.label = label;
        event.reportLine = statementLine > 0 ? statementLine : event.line;
        event.statement = statementId;
        return event;
    }

    // ---- where a decision is in the source ----

    // The parts of the source a decision tells about: [{hits: which count of the decision it is evaluated as, span}].
    private List<Part> partsOf(List<Object> nodes, String... hits) {
        List<Part> parts = new ArrayList<>();
        for (int i = 0; i < nodes.size(); i++) {
            parts.add(new Part(hits[i], spanOf(nodes.get(i))));
        }
        // a ternary's two parts, or the two sides of ?: , that overlap are not told apart: neither is given
        if (parts.size() == 2 && parts.get(0).span != null && parts.get(1).span != null && parts.get(1).span.from.before(parts.get(0).span.to)) {
            parts.get(0).span = null;
            parts.get(1).span = null;
        }
        return parts;
    }

    private Spans.Span spanOf(Object node) {
        int[] bounds = {-1, -1};
        extent(node, bounds, extents);
        if (bounds[0] < 0 || bounds[1] <= bounds[0]) {
            return null;
        }
        if (spans == null) {
            String source = sourceText;
            if (source == null) {
                try {
                    source = new String(Files.readAllBytes(Paths.get(sourcePath)), StandardCharsets.UTF_8);
                } catch (java.io.IOException e) {
                    throw new IllegalStateException("cannot read " + sourcePath + ": " + e.getMessage(), e);
                }
            }
            // The parser's offsets do not count a byte order mark (its columns do not either), so the text is read without it.
            spans = new Spans(!source.isEmpty() && source.charAt(0) == 65279 ? source.substring(1) : source);
        }
        return spans.close(bounds[0], bounds[1]);
    }

    /**
     * Widens {@code bounds} to the positions of the node and of everything under it. What a node holds is kept in {@code known} (by identity): every
     * operand of a long chain holds the ones before it, and each is asked for its extent. No recursion: a chain is as deep as it is long.
     */
    static void extent(Object node, int[] bounds, Map<Object, int[]> known) {
        if (!(node instanceof Map || node instanceof List)) {
            return;
        }
        java.util.Deque<Object> todo = new java.util.ArrayDeque<>();
        todo.push(node);
        while (!todo.isEmpty()) {
            Object current = todo.peek();
            if (known.containsKey(current)) {
                todo.pop();
                continue;
            }
            int[] own = {-1, -1};
            boolean ready = true;
            boolean isNode = current instanceof Map;
            if (isNode) {
                Object start = Ast.get(current, "start");
                Object end = Ast.get(current, "end");
                if (Ast.isStruct(start) && Ast.get(start, "offset") != null) {
                    own[0] = Ast.intOf(start, "offset");
                }
                if (Ast.isStruct(end) && Ast.get(end, "offset") != null) {
                    own[1] = Math.max(-1, Ast.intOf(end, "offset"));
                }
            }
            Iterable<?> children = isNode ? Ast.map(current).entrySet() : (List<?>) current;
            for (Object item : children) {
                Object child = item;
                if (isNode) {
                    Map.Entry<?, ?> entry = (Map.Entry<?, ?>) item;
                    String key = String.valueOf(entry.getKey());
                    if (Ast.isPositionKey(key) || key.equalsIgnoreCase("type")) {
                        continue;
                    }
                    child = entry.getValue();
                }
                if (!(child instanceof Map || child instanceof List)) {
                    continue;
                }
                int[] held = known.get(child);
                if (held == null) {
                    todo.push(child);
                    ready = false;
                } else if (ready) {
                    widen(own, held);
                }
            }
            if (ready) {
                known.put(current, own);
                todo.pop();
            }
        }
        widen(bounds, known.get(node));
    }

    private static void widen(int[] bounds, int[] own) {
        if (own[0] >= 0 && (bounds[0] < 0 || own[0] < bounds[0])) {
            bounds[0] = own[0];
        }
        bounds[1] = Math.max(bounds[1], own[1]);
    }

    /** A child of a node: "listed" is true for the elements of a body (the statements, whatever their type). */
    private static final class Child {
        final Object node;
        final boolean listed;

        Child(Object node, boolean listed) {
            this.node = node;
            this.listed = listed;
        }
    }

    // The children of a node in the order the code runs them: lists keep theirs, the others are put in source order.
    private static List<Child> children(Map<String, Object> node) {
        List<Child> found = new ArrayList<>();
        for (Map.Entry<String, Object> entry : node.entrySet()) {
            String key = entry.getKey();
            if (Ast.isPositionKey(key) || key.equalsIgnoreCase("type")) {
                continue;
            }
            Object value = entry.getValue();
            if (value instanceof List) {
                for (Object item : (List<?>) value) {
                    if (item instanceof Map || item instanceof List) {
                        found.add(new Child(item, key.equalsIgnoreCase("body")));
                    }
                }
            } else if (value instanceof Map) {
                found.add(new Child(value, false));
            }
        }
        // the same comparator as the CFML sort: a node with no offset is equal to every other (that is how the reference orders them)
        found.sort((a, b) -> {
            int oa = startOffset(a.node);
            int ob = startOffset(b.node);
            return oa == -1 || ob == -1 ? 0 : oa - ob;
        });
        return found;
    }

    private static int startOffset(Object node) {
        if (Ast.isStruct(node) && Ast.has(node, "start") && Ast.has(Ast.get(node, "start"), "offset")) {
            return Ast.intOf(Ast.get(node, "start"), "offset");
        }
        return -1;
    }

    // ---- the state of a statement ----

    private static final class StatementState {
        int outerLine;
        int outerId;
        boolean statement;
    }

    // Starts a statement when the node is one (see walk()); returns what leave() needs.
    private StatementState enter(Object node, boolean listed) {
        return enter(node, listed, 0);
    }

    // line: the line the statement is reported on, when it is not the one of its position (an else if); 0 for that one
    private StatementState enter(Object node, boolean listed, int line) {
        StatementState state = new StatementState();
        state.outerLine = statementLine;
        state.outerId = statementId;
        String type = Ast.typeOf(node);
        // The text between the tags of a template is a statement that outputs a string literal: no jump is in it, and its lines
        // would otherwise take the jumps of the tag next to it.
        boolean text = type.equals("ExpressionStatement") && Ast.isStruct(node) && Ast.has(node, "expression") && Ast.isType(Ast.get(node, "expression"), "StringLiteral");
        // The position of a statement is its own, or the one of its expression when the statement has none (a var x = ... ;).
        Object bounds = node;
        if (type.equals("ExpressionStatement") && !Ast.has(node, "start") && Ast.has(node, "expression") && Ast.isStruct(Ast.get(node, "expression"))) {
            bounds = Ast.get(node, "expression");
        }
        state.statement = (listed || STATEMENT_TYPE.matcher(type).find() || type.equals("CFMLTag")) && !text && Ast.lineOf(bounds) > 0;
        if (state.statement) {
            // Where it ends is found while walking, from what is in it: the end of a statement is where the next one starts.
            statementCount++;
            statementId = statementCount;
            statementLine = line > 0 ? line : Ast.lineOf(bounds);
            ranges.put(statementId, new Range(statementLine, statementLine));
        }
        if (!text) {
            widen(node);
        }
        return state;
    }

    // the line of the if of an else if (the test starts on the next line when the condition is on its own line)
    private int elseIfLine(Object test) {
        Object start = Ast.get(test, "start");
        return Ast.isStruct(start) && Ast.has(start, "offset") ? elseIf.line(Ast.intOf(start, "offset"), Ast.intOf(start, "line")) : 0;
    }

    private void leave(StatementState state) {
        if (state.statement && state.outerId != 0) {
            Range outer = ranges.get(state.outerId);
            outer.last = Math.max(outer.last, ranges.get(statementId).last);
        }
        statementLine = state.outerLine;
        statementId = state.outerId;
    }

    // The statement being walked reaches at least the last line of what is in it.
    private void widen(Object node) {
        if (statementId == 0 || !Ast.isStruct(node) || !Ast.has(node, "end") || !Ast.has(Ast.get(node, "end"), "line")) {
            return;
        }
        Object end = Ast.get(node, "end");
        int last = Ast.intOf(end, "line");
        // a tag ends where the next line starts: that line is not part of it
        if (Ast.has(end, "column") && Ast.intOf(end, "column") <= 1 && Ast.has(node, "start") && last > Ast.intOf(Ast.get(node, "start"), "line")) {
            last--;
        }
        Range range = ranges.get(statementId);
        range.last = Math.max(range.last, last);
    }

    // The jumps of the statements and expressions below a node, whatever they are. The line a branch is reported on is the one of the
    // statement it is in, the line it is matched on is the one of its own construct.
    private void walk(Object node, List<Event> events, boolean skip, boolean listed) {
        StatementState state = enter(node, listed);
        try {
            visit(node, events, skip);
            if (state.statement) {
                // Lucee runs the code that closes a try before a return, for each try the return is in
                if (Ast.typeOf(node).equals("ReturnStatement")) {
                    for (int depth = 1; depth <= tryDepth; depth++) {
                        events.add(event("skip", "try", node, ""));
                    }
                }
            }
        } finally {
            leave(state);
        }
    }

    private void visit(Object node, List<Event> events, boolean skip) {
        if (node instanceof List) {
            for (Object item : (List<?>) node) {
                walk(item, events, skip, false);
            }
            return;
        }
        Map<String, Object> map = Ast.map(node);
        if (map == null) {
            return;
        }
        String type = Ast.typeOf(map);
        String op = Ast.text(map, "operator", "");
        switch (type) {
            case ChainLimit.TYPE:
                // how many jumps there are in it is not known: the statement is left out (see count())
                events.add(event(TOO_LONG, TOO_LONG, map, ""));
                return;
            case "CastExpression":
                walk(map.get("argument"), events, skip, false);
                return;
            case "TryStatement":
                visitTry(map, events, skip);
                return;
            case "NullLiteral":
                // Lucee tests the null it pushes: one jump that is not a decision
                events.add(event("skip", "null", map, ""));
                return;
            case "BinaryExpression":
                if (op.equalsIgnoreCase("AND") || op.equalsIgnoreCase("OR")) {
                    String kind = op.equalsIgnoreCase("AND") ? "and" : "or";
                    // the whole expression is told by both of its decisions: from the start of the left operand to the end of the right one
                    Spans.Span whole = skip ? null : Spans.join(spanOf(map.get("left")), spanOf(map.get("right")));
                    test(map.get("left"), events, skip ? "skip" : "operand", kind, "left", skip, whole);
                    test(map.get("right"), events, skip ? "skip" : "operand", kind, "right", skip, whole);
                    return;
                }
                if (op.equalsIgnoreCase("ELVIS")) {
                    visitElvis(map, events, skip);
                    return;
                }
                if (isCompare(op)) {
                    walk(map.get("left"), events, skip, false);
                    walk(map.get("right"), events, skip, false);
                    events.add(event("skip", "compare", map, ""));
                    return;
                }
                break;
            case "UnaryExpression":
                if (op.equalsIgnoreCase("NOT")) {
                    test(map.get("argument"), events, "skip", "not", "", skip, null);
                    return;
                }
                break;
            case "ConditionalExpression":
                test(map.get("test"), events, skip ? "skip" : "ternary", "ternary", "", skip, null);
                if (duplicatedAlternate(map)) {
                    // Lucee before 7.1.2.130 (LDEV-5977) gives the consequent as the alternate too: the real alternate is not in the AST. The
                    // test of the ternary is right and has no spans; when the consequent holds jumps of its own the statement is left out,
                    // since a real alternate with as many of them would be matched with the wrong source.
                    int before = events.size();
                    walk(map.get("consequent"), events, skip, false);
                    if (events.size() > before && !skip) {
                        events.add(event("poison", "ternary", map, ""));
                    }
                    return;
                }
                if (!skip) {
                    Event ternary = events.get(events.size() - 1);
                    ternary.parts = partsOf(Arrays.asList(map.get("consequent"), map.get("alternate")), "first", "second");
                    // the whole: from the start of the test to the end of the alternate (nothing when the results are not told apart)
                    ternary.condition = ternary.parts.get(0).span == null || ternary.parts.get(1).span == null ? null
                        : Spans.join(spanOf(map.get("test")), ternary.parts.get(1).span);
                }
                walk(map.get("consequent"), events, skip, false);
                walk(map.get("alternate"), events, skip, false);
                return;
            case "IfStatement":
            case "WhileStatement":
            case "DoWhileStatement":
            case "ForStatement":
                // The decision of an if / while / for is counted from the statements (Branches): its test jump is not one.
                // The header of a for is compiled in an order that is not the one of the source: its jumps are counted, not used.
                boolean inFor = type.equals("ForStatement");
                for (String child : orderedKeys(map)) {
                    if (child.equalsIgnoreCase("test")) {
                        if (!Ast.has(map, "test")) {
                            // The reference reads node.test, which is not there for a for (;;): it fails, and so does the analysis of the
                            // expressions of the file (reported as analysis-failed). Mirrored, not fixed: see docs/java-analysis.md.
                            throw new IllegalStateException("key [TEST] doesn't exist");
                        }
                        // An else if has no position, but its test has: the jumps of the test are on the line of the else if. The same
                        // for a do-while, which has no position at all.
                        boolean chained = (type.equals("IfStatement") || type.equals("DoWhileStatement")) && !Ast.has(map, "start");
                        StatementState entered = chained ? enter(map.get("test"), true, type.equals("IfStatement") ? elseIfLine(map.get("test")) : 0) : null;
                        test(map.get("test"), events, "skip", "test", "", skip || inFor, null);
                        if (chained) {
                            leave(entered);
                        }
                    } else if (Ast.has(map, child)) {
                        walk(map.get(child), events, skip || (inFor && !child.equalsIgnoreCase("body")), false);
                    }
                }
                return;
            case "CFMLTag":
                if (Ast.isTrue(map.get("isBuiltIn")) && (Ast.text(map, "name", "").equalsIgnoreCase("if") || Ast.text(map, "name", "").equalsIgnoreCase("elseif"))) {
                    for (Object attribute : Ast.listOrEmpty(map.get("attributes"))) {
                        test(Ast.get(attribute, "value"), events, "skip", "test", "", skip, null);
                    }
                    walk(map.containsKey("body") ? map.get("body") : Collections.emptyList(), events, skip, false);
                    return;
                }
                break;
            default:
                break;
        }
        // a function body is another method: the tries around the function are not around its returns
        int savedDepth = tryDepth;
        if (FUNCTION_TYPE.matcher(type).find()) {
            tryDepth = 0;
        }
        // Lucee compiles nothing for what follows a return in the same block, so no jump is expected from it
        boolean dead = false;
        int[] around = loopJumps(map);
        int before = around[0];
        try {
            for (Child child : children(map)) {
                if (!Ast.typeOf(child.node).equals("Attribute")) {
                    while (before > 0) {
                        events.add(event("skip", "loop", map, ""));
                        before--;
                    }
                }
                walk(child.node, dead && child.listed ? new ArrayList<>() : events, skip, child.listed);
                dead = dead || (child.listed && Ast.typeOf(child.node).equals("ReturnStatement"));
            }
            int remaining = before + around[1];
            while (remaining > 0) {
                events.add(event("skip", "loop", map, ""));
                remaining--;
            }
        } finally {
            tryDepth = savedDepth;
        }
    }

    // The left side of a ?: is computed, then tested for null, then the right side is. A variable is compiled where it stands; anything
    // else (a call, a ternary, an other ?:, new, a literal, a static access) in a method of its own, whose jumps are listed after those
    // of the statement.
    private void visitElvis(Map<String, Object> node, List<Event> events, boolean skip) {
        Event elvis = event(skip ? "skip" : "elvis", "elvis", node, "");
        if (!skip) {
            elvis.parts = partsOf(Arrays.asList(node.get("left"), node.get("right")), "reached", "second");
            elvis.condition = Spans.join(elvis.parts.get(0).span, elvis.parts.get(1).span);
        }
        int method = isVariable(node.get("left")) ? 0 : ++hoisted;
        int statement = statementId;
        int from = events.size();
        walk(node.get("left"), events, skip, false);
        events.add(elvis);
        walk(node.get("right"), events, skip, false);
        if (method != 0) {
            // what was added, in this statement (not in a function written in the expression) and not in an inner method
            for (Event event : events.subList(from, events.size())) {
                if (event.statement == statement && event.method == 0) {
                    event.method = method;
                }
            }
        }
    }

    // Whether Lucee reads the node as a variable made of names only: a, a.b, a[x], a?.b and the scopes, whatever x is.
    private static boolean isVariable(Object node) {
        Object current = node;
        while (Ast.typeOf(current).equals("MemberExpression") && !Ast.isTrue(Ast.get(current, "static"))) {
            current = Ast.get(current, "object");
        }
        // LegacyTree: a variable is one node, which says whether something is called in it
        return Ast.typeOf(current).equals("Identifier") || Ast.isTrue(Ast.get(node, "plain"));
    }

    private static boolean isCompare(String op) {
        for (String candidate : COMPARE) {
            if (candidate.equalsIgnoreCase(op)) {
                return true;
            }
        }
        return false;
    }

    // The jumps of a tag loop that are not a decision of the source: {before its body, after it}. Only the forms that were checked are
    // known (an array has both, a collection the one before, a list the one after).
    private static int[] loopJumps(Map<String, Object> node) {
        int[] none = {0, 0};
        if (!Ast.isType(node, "CFMLTag") || !Ast.isTrue(node.get("isBuiltIn")) || !Ast.text(node, "name", "").equalsIgnoreCase("loop")) {
            return none;
        }
        List<String> names = new ArrayList<>();
        for (Object attribute : Ast.listOrEmpty(node.get("attributes"))) {
            names.add(Ast.isStruct(attribute) && Ast.has(attribute, "name") && Ast.text(attribute, "name", null) != null ? Ast.text(attribute, "name", "").toLowerCase() : "?");
        }
        if (names.contains("?") || names.contains("from") || names.contains("to") || names.contains("condition") || names.contains("query")) {
            return none;
        }
        if (names.contains("array")) {
            return new int[] {1, 1};
        }
        if (names.contains("collection")) {
            return new int[] {1, 0};
        }
        if (names.contains("list")) {
            return new int[] {0, 1};
        }
        return none;
    }

    // try { body } catch (type e) { handler } ...: what Lucee compiles around them, in code order, is
    //   body, one jump (is it an abort?), then for each handler a jump when it has a type, its body, and two jumps at the end
    // and a return in the body is preceded by one jump per try it is in. Shapes that were not checked are matched without these jumps.
    private void visitTry(Map<String, Object> node, List<Event> events, boolean skip) {
        List<Object> handlers = Ast.listOrEmpty(node.get("handlers"));
        Object lastOfBody = Ast.has(node, "body") ? deepestLast(node.get("body")) : null;
        Object lastHandler = !handlers.isEmpty() && Ast.has(handlers.get(handlers.size() - 1), "body") ? deepestLast(Ast.get(handlers.get(handlers.size() - 1), "body")) : null;
        // The two ends are independent: a body that ends with a loop still tells where the jumps after the last handler are.
        boolean known = Ast.has(node, "body") && !handlers.isEmpty() && !Ast.has(node, "finalizer");
        for (Object handler : handlers) {
            known = known && Ast.has(handler, "body") && !contains(Ast.get(handler, "body"), "BreakStatement", "ContinueStatement");
        }
        known = known && !contains(node.get("body"), "BreakStatement", "ContinueStatement");
        if (!known) {
            // A shape that was not checked (a finally, an empty handler): its statements are matched without the jumps of the try.
            for (Child child : children(node)) {
                walk(child.node, events, skip, child.listed);
            }
            return;
        }
        // The jumps after the last statement of the body, and after the last statement of the last handler: two, but the code after the
        // try is only there when something can get to it (not when the body and every handler end with a return).
        boolean reachable = !(endsWithReturn(node.get("body")) && allEndWithReturn(handlers));
        tryDepth++;
        try {
            walk(node.get("body"), events, skip, false);
            if (Ast.isStruct(lastOfBody)) {
                addNoise(endLineOf(lastOfBody), 1, events);
            }
            for (Object handler : handlers) {
                if (isTyped(handler)) {
                    addNoise(catchLine(handler), 1, events);
                }
                walk(Ast.get(handler, "body"), events, skip, false);
            }
            if (Ast.isStruct(lastHandler)) {
                addNoise(endLineOf(lastHandler), reachable ? 2 : 1, events);
            }
        } finally {
            tryDepth--;
        }
    }

    // jumps that Lucee adds, at a line of the source
    private void addNoise(int line, int count, List<Event> events) {
        if (line > 0 && count > 0) {
            noise.add(new int[] {line, count, events.size()});
        }
    }

    private static int endLineOf(Object statement) {
        Object bounds = statementBounds(statement);
        Object end = Ast.get(bounds, "end");
        return Ast.isStruct(end) && Ast.get(end, "line") instanceof Number ? Ast.intOf(end, "line") : 0;
    }

    // the line of catch (type name): where the variable is declared
    private static int catchLine(Object handler) {
        Object param = Ast.get(handler, "param");
        Object name = Ast.isStruct(param) && Ast.has(param, "name") ? Ast.get(param, "name") : null;
        Object start = Ast.get(name, "start");
        return Ast.isStruct(name) && Ast.isStruct(start) && Ast.get(start, "line") instanceof Number ? Ast.intOf(start, "line") : 0;
    }

    // any is the type that catches everything: the others are tested
    private static boolean isTyped(Object handler) {
        Object param = Ast.get(handler, "param");
        String type = Ast.isStruct(param) ? Ast.text(param, "type", "") : "";
        return !type.isEmpty() && !type.equalsIgnoreCase("any");
    }

    private static boolean endsWithReturn(Object block) {
        List<Object> body = Ast.isStruct(block) ? Ast.listOrEmpty(Ast.get(block, "body")) : Collections.emptyList();
        return !body.isEmpty() && Ast.typeOf(body.get(body.size() - 1)).equals("ReturnStatement");
    }

    private static boolean allEndWithReturn(List<Object> handlers) {
        for (Object handler : handlers) {
            if (!Ast.has(handler, "body") || !endsWithReturn(Ast.get(handler, "body"))) {
                return false;
            }
        }
        return true;
    }

    // The last statement the code of a block ends with: into a block, and into the last branch of an if. null when it is not a plain statement.
    private Object deepestLast(Object node) {
        String type = Ast.typeOf(node);
        if (type.equals("BlockStatement")) {
            List<Object> body = Ast.listOrEmpty(Ast.get(node, "body"));
            return body.isEmpty() ? null : deepestLast(body.get(body.size() - 1));
        }
        if (type.equals("IfStatement") && compilerTree) {
            // the compiler of the engines parsed by the compiler (before 7.0.1.100) numbers what follows an if with the line its statement ends at (the next token after
            // its closing brace), not with the one of the last statement inside it
            return endLineOf(node) > 0 ? node : null;
        }
        if (type.equals("IfStatement")) {
            if (Ast.has(node, "alternate")) {
                return deepestLast(Ast.get(node, "alternate"));
            }
            return Ast.has(node, "consequent") ? deepestLast(Ast.get(node, "consequent")) : null;
        }
        if (type.equals("TryStatement")) {
            List<Object> handlers = Ast.listOrEmpty(Ast.get(node, "handlers"));
            if (Ast.has(node, "finalizer") || handlers.isEmpty() || !Ast.has(handlers.get(handlers.size() - 1), "body")) {
                return null;
            }
            return deepestLast(Ast.get(handlers.get(handlers.size() - 1), "body"));
        }
        if (type.matches(".*(For|ForIn|ForOf|While|DoWhile|Switch)Statement") || type.equals("CFMLTag") || !Ast.isStruct(node)) {
            return null;
        }
        return Ast.lineOf(statementBounds(node)) > 0 ? node : null;
    }

    private static Object statementBounds(Object node) {
        if (Ast.typeOf(node).equals("ExpressionStatement") && !Ast.has(node, "start") && Ast.has(node, "expression") && Ast.isStruct(Ast.get(node, "expression"))) {
            return Ast.get(node, "expression");
        }
        return node;
    }

    // whether a node, not looking into functions, holds a statement of one of the types
    private static boolean contains(Object node, String... types) {
        if (node instanceof List) {
            for (Object item : (List<?>) node) {
                if (contains(item, types)) {
                    return true;
                }
            }
            return false;
        }
        Map<String, Object> map = Ast.map(node);
        if (map == null) {
            return false;
        }
        String type = Ast.typeOf(map);
        if (Ast.typeMatches(type, types)) {
            return true;
        }
        if (FUNCTION_TYPE.matcher(type).find()) {
            return false;
        }
        for (Child child : children(map)) {
            if (contains(child.node, types)) {
                return true;
            }
        }
        return false;
    }

    // test(x): the jumps that compute x, then the one that tests its value; that one is the decision of the consumer
    private void test(Object node, List<Event> events, String role, String kind, String label, boolean skip, Spans.Span condition) {
        walk(node, events, skip, false);
        Event decision = event(role, kind, Ast.isStruct(node) ? node : null, label);
        // the operand of AND / OR is what the decision tells about (the parts of a ternary are set by its caller)
        if (role.equals("operand")) {
            decision.parts = partsOf(Collections.singletonList(node), "reached");
            decision.condition = condition;
        }
        events.add(decision);
    }

    private static List<String> orderedKeys(Map<String, Object> node) {
        List<String> keys = new ArrayList<>(Arrays.asList("test", "init", "update", "consequent", "alternate", "body"));
        List<String> extra = new ArrayList<>();
        for (String key : node.keySet()) {
            boolean known = false;
            for (String candidate : keys) {
                known = known || candidate.equalsIgnoreCase(key);
            }
            if (!Ast.isPositionKey(key) && !key.equalsIgnoreCase("type") && !known) {
                extra.add(key);
            }
        }
        keys.addAll(extra);
        return keys;
    }
}
