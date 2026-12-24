package io.github.xdecock.luceecoverage.analysis;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Internal; feeds capabilities().astQuirks (via the labels): which position quirks of Lucee's own AST the running engine has, found by parsing a
 * small source of ours ({@link #SOURCE}, one marked construct per quirk) and comparing what the tree says with what the text says. A
 * feature test: node types, start/end offsets and the probe's own text only, no version number. The same rule is in cfml/AstQuirks.cfc,
 * which stays the reference (keep the two equal).
 *
 * <p>The quirks (contract 4.4, "Lucee's own AST quirks"; offsets 0-based, end exclusive):
 * q1 a node's end includes the blanks after it; q2 if / for / while / switch start after the keyword; q3 child before parent ({@code i++ < n}
 * starts at {@code ++}); q4 some nodes have no position; q5 {@code new X()} spans only {@code new }, a closure starts after {@code function};
 * q6 a member expression has only its first part; q7 the column is 0-based on line 1 and 1-based on the later lines; q8 a call takes the blanks before its
 * {@code ;}; q9 a do/while has no start; q10 the parts of a {@code var} have no position; q11 the {@code else if} arm starts at its {@code else} and ends where the whole
 * chain ends; q12 a unary plus makes no node; q13 a script-form tag is lowered to nodes that all carry the extent of the whole tag;
 * q14 the brackets of a parenthesised operand are not in the extent of the enclosing binary expression; q15 the number inside the brackets of a member access is a StringLiteral. Each is "true"
 * (present), "false" (absent) or "unknown" (the probe cannot tell: the node is missing, the parse failed); the finer findings are in
 * "parts", what was read in "evidence".
 */
public final class AstQuirks {

    /** The probe: every construct has a marker name (q1a ...) that is found in the tree by its name, and in the text by its spelling. */
    public static final String[] LINES = {
        "component { function f( q7n ) { q7a = 1;",
        "        q1a = 0 ;",
        "        q1b = \"s\" ;",
        "        if ( q2a ) {",
        "            q2x = 1;",
        "        }",
        "",
        "        // q2 trailing comment",
        "",
        "        while ( q2w ) { q2y = 1; }",
        "        for ( q2i = 0; q2i < 3; q2i = q2i + 1 ) { q2z = 1; }",
        "        q3a = q3i++ < q3n;",
        "        q3c = q3n > 0 ? \"p\" : \"z\";",
        "        q4a = null;",
        "        q4b( 1 );",
        "        q8a = q8f( 1 ) ;",
        "        if ( q4c ) { q4x = 1; } else if ( q4d ) { q4y = 1; }",
        "        do { q9z = 1; } while ( q9w );",
        "        switch ( q4s ) { case 1: q4t = 1; break; }",
        "        q4o = { q4k : 1 };",
        "        var q10v = 1;",
        "        q5a = new q5X();",
        "        q5b = function() { return 1; };",
        "        q6a = q6o.q6p.q6q;",
        "        q6b = q6o.q6m( 1 );",
        "        q7b = 1;",
        "        if ( q11a ) { q11x = 1; } else if ( q11b ) { q11y = 1; } else { q11z = 1; }",
        "        q12a = +q12y;",
        "        lock name=\"q13n\" { q13x = 1; }",
        "        q14a = q14x - ( q14y * q14z );",
        "        q14b = ( q14y * q14z ) + 1;",
        "        q15a[ 1 ] = q15n;",
        "        q15b = q15a[ 2 ];",
        "        q15c = q15a[ \"k\" ];",
        "        q15d = q15a[ q15i ];",
        "    }",
        "}"
    };

    /** The source that is parsed. */
    public static final String SOURCE = String.join("\n", LINES);

    private static final String[] QUIRKS = {"q1", "q2", "q3", "q4", "q5", "q6", "q7", "q8", "q9", "q10", "q11", "q12", "q13", "q14", "q15"};

    /**
     * The label of each quirk in {@code capabilities().astQuirks} (contract 4.4): the one place of the table in Java, cfml/AstQuirks.cfc holds the
     * same one (the equivalence harness compares them).
     */
    public static final Map<String, String> LABELS = labelTable();

    private static Map<String, String> labelTable() {
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put("q1", "ast-extent-trailing-whitespace");
        labels.put("q2", "ast-statement-starts-after-keyword");
        labels.put("q3", "ast-child-before-parent");
        labels.put("q4", "ast-node-without-position");
        labels.put("q5", "ast-new-and-closure-span");
        labels.put("q6", "ast-member-first-part-only");
        labels.put("q7", "ast-column-base-differs");
        labels.put("q8", "ast-call-extent-before-semicolon");
        labels.put("q9", "ast-do-while-without-start");
        labels.put("q10", "ast-var-children-without-position");
        labels.put("q11", "ast-else-if-spans-chain");
        labels.put("q12", "ast-unary-plus-without-node");
        labels.put("q13", "ast-lowered-tag-shares-extent");
        labels.put("q14", "ast-parenthesis-not-in-extent");
        labels.put("q15", "ast-index-literal-as-string");
        return java.util.Collections.unmodifiableMap(labels);
    }

    /**
     * The labels of the quirks the probe found present, sorted: {@code "true"} puts a label in, {@code "false"}, {@code "unknown"}, a missing key,
     * garbage and every other key ({@code parts}, {@code evidence}, {@code parser}, {@code error}) leave it out.
     *
     * @param probe what {@code inspect} answers (q1 .. q15 -> "true" | "false" | "unknown"), or null
     */
    public static List<String> labels(Map<String, ?> probe) {
        List<String> present = new ArrayList<>();
        if (probe != null) {
            for (Map.Entry<String, String> label : LABELS.entrySet()) {
                if ("true".equals(probe.get(label.getKey()))) {
                    present.add(label.getValue());
                }
            }
        }
        java.util.Collections.sort(present);
        return present;
    }

    private final String source;
    private final List<Item> nodes = new ArrayList<>();
    private final Map<String, Object> found = new LinkedHashMap<>();
    private final Map<String, Object> parts = new LinkedHashMap<>();
    private final Map<String, Object> evidence = new LinkedHashMap<>();

    private static final class Item {
        final Object node;
        final Object parent;
        final int depth;

        Item(Object node, Object parent, int depth) {
            this.node = node;
            this.parent = parent;
            this.depth = depth;
        }
    }

    private AstQuirks(String source) {
        this.source = source;
    }

    /**
     * @param ast    the parse of {@link #SOURCE} (a tree of maps and lists, from astFromPath or from the compiler: see LegacyTree)
     * @param source the text that was parsed
     * @param error  why there is no tree (null or empty when there is)
     * @return q1 .. q15 ("true", "false", "unknown"), parts, evidence, and error (only when the parse failed)
     */
    public static Map<String, Object> inspect(Object ast, String source, String error) {
        AstQuirks probe = new AstQuirks(source);
        for (String quirk : QUIRKS) {
            probe.found.put(quirk, "unknown");
        }
        probe.found.put("parts", probe.parts);
        probe.found.put("evidence", probe.evidence);
        if (error != null && !error.isEmpty()) {
            probe.found.put("error", error);
            return probe.found;
        }
        probe.collect(ast, null, 0);
        probe.q1();
        probe.q2();
        probe.q3();
        probe.q4();
        probe.q5();
        probe.q6();
        probe.q7();
        probe.q8();
        probe.q9();
        probe.q10();
        probe.q11();
        probe.q12();
        probe.q13();
        probe.q14();
        probe.q15();
        return probe.found;
    }

    // ---- the quirks

    private void q1() {
        Object right = assigned("q1a");
        String text = sliceOf(right);
        if (text == null || !rtrim(text).equals("0")) {
            note("q1", "unknown", describe(right));
            return;
        }
        note("q1", !text.equals(rtrim(text)) ? "true" : "false", describe(right));
        String string = sliceOf(assigned("q1b"));
        parts.put("q1String", string == null ? "unknown" : string.equals("\"s\"") ? "false" : rtrim(string).equals("\"s\"") ? "true" : "unknown");
    }

    private void q2() {
        String[][] keywords = {
            {"IfStatement", "q2a", "if ( q2a", "q2If"},
            {"WhileStatement", "q2w", "while ( q2w", "q2While"},
            {"ForStatement", "q2i", "for ( q2i", "q2For"},
            {"SwitchStatement", "q4s", "switch ( q4s", "q2Switch"}
        };
        List<String> states = new ArrayList<>();
        List<String> shown = new ArrayList<>();
        for (String[] k : keywords) {
            Object node = statementOf(k[0], k[1]);
            int at = offsetOf(k[2]);
            int start = position(node, "start");
            String state = "unknown";
            if (start >= 0) {
                state = start > at ? "true" : start == at ? "false" : "unknown"; // before the keyword is not a quirk of this kind: the probe cannot tell
            }
            parts.put(k[3], state);
            states.add(state);
            shown.add(k[3] + " " + describe(node) + " (keyword at " + at + ")");
        }
        // an `if` also ends after the blank lines and comments that follow it
        Object ifNode = statementOf("IfStatement", "q2a");
        int closing = source.indexOf('}', offsetOf("q2x = 1;"));
        int end = position(ifNode, "end");
        parts.put("q2IfEnd", end < 0 ? "unknown" : end > closing + 1 ? "true" : end == closing + 1 ? "false" : "unknown");
        shown.add("q2IfEnd closing brace ends at " + (closing + 1));
        note("q2", combine(states), String.join("; ", shown));
    }

    private void q3() {
        Object binary = statementOf("BinaryExpression", "q3i");
        Object ident = identifier("q3i");
        Object left = Ast.get(binary, "left"); // the postfix update: an UpdateExpression (7.1, 8.0), a UnaryExpression (7.0): its type is not read
        int identStart = position(ident, "start");
        int leftStart = position(left, "start");
        int binStart = position(binary, "start");
        String state = "unknown";
        if (identStart >= 0 && leftStart >= 0) {
            state = leftStart > identStart ? "true" : leftStart == identStart ? "false" : "unknown";
        }
        parts.put("q3Binary", identStart < 0 || binStart < 0 ? "unknown" : binStart > identStart ? "true" : binStart == identStart ? "false" : "unknown");
        // the conditional: does it start after its own test? (a finding of its own, in "parts": it does not change the state of q3)
        Object conditional = assigned("q3c");
        int testStart = position(Ast.get(conditional, "test"), "start");
        int condStart = position(conditional, "start");
        parts.put("q3Conditional", testStart < 0 || condStart < 0 ? "unknown" : condStart > testStart ? "true" : condStart == testStart ? "false" : "unknown");
        evidence.put("q3Conditional", "ConditionalExpression " + describe(conditional) + ", its test " + describe(Ast.get(conditional, "test")));
        note("q3", state, "left of the comparison " + describe(left) + ", the variable " + describe(ident) + ", BinaryExpression " + describe(binary));
    }

    private void q4() {
        Map<String, Object> checks = new LinkedHashMap<>();
        checks.put("q4Null", assigned("q4a"));
        checks.put("q4Callee", calleeOf("q4b"));
        Object guarded = statementOf("IfStatement", "q2a");
        checks.put("q4Block", Ast.get(guarded, "consequent"));
        Object outer = statementOf("IfStatement", "q4c");
        checks.put("q4ElseIf", Ast.get(outer, "alternate"));
        Object switched = statementOf("SwitchStatement", "q4s");
        checks.put("q4SwitchCase", switched == null ? null : firstOf(switched, "SwitchCase"));
        Object object = assigned("q4o");
        Object property = object == null ? null : firstOf(object, "Property");
        checks.put("q4Property", property != null || object == null ? property : firstOf(object, "NamedArgument")); // a call with named arguments on Lucee 7.0
        List<String> states = new ArrayList<>();
        List<String> shown = new ArrayList<>();
        // a node "has no position" when it has no start
        for (Map.Entry<String, Object> check : checks.entrySet()) {
            Object node = check.getValue();
            String state = !Ast.isStruct(node) ? "unknown" : position(node, "start") < 0 ? "true" : "false";
            parts.put(check.getKey(), state);
            states.add(state);
            shown.add(check.getKey() + " " + describe(node));
        }
        note("q4", combine(states), String.join("; ", shown));
    }

    private void q5() {
        List<String> states = new ArrayList<>();
        List<String> shown = new ArrayList<>();
        Object created = assigned("q5a");
        int at = offsetOf("new q5X()");
        int length = "new q5X()".length();
        int end = position(created, "end");
        String state = end < 0 || position(created, "start") < 0 ? "unknown" : end < at + length ? "true" : "false";
        parts.put("q5New", state);
        states.add(state);
        shown.add("q5New " + describe(created) + " (the expression is " + at + "-" + (at + length) + ")");
        Object closure = assigned("q5b");
        int keyword = offsetOf("function() { return 1; }");
        int start = position(closure, "start");
        state = start < 0 ? "unknown" : start > keyword ? "true" : start == keyword ? "false" : "unknown";
        parts.put("q5Closure", state);
        states.add(state);
        shown.add("q5Closure " + describe(closure) + " (the keyword is at " + keyword + ")");
        note("q5", combine(states), String.join("; ", shown));
    }

    private void q6() {
        List<String> states = new ArrayList<>();
        List<String> shown = new ArrayList<>();
        String[][] checks = {{"q6Chain", "q6a", "q6o.q6p.q6q"}, {"q6Call", "q6b", "q6o.q6m( 1 )"}};
        for (String[] check : checks) {
            Object node = assigned(check[1]);
            String slice = sliceOf(node);
            String state = "unknown";
            if (slice != null) {
                String covered = slice.trim();
                state = covered.equals(check[2]) ? "false" : covered.length() < check[2].length() && check[2].startsWith(covered) ? "true" : "unknown";
            }
            parts.put(check[0], state);
            states.add(state);
            shown.add(check[0] + " " + describe(node));
        }
        note("q6", combine(states), String.join("; ", shown));
    }

    private void q7() {
        int first = baseOf(identifier("q7a"));
        int later = baseOf(identifier("q7b"));
        String state = "unknown";
        if ((first == 0 || first == 1) && (later == 0 || later == 1)) {
            state = first != later ? "true" : "false";
        }
        note("q7", state, "q7a (line 1) column base " + first + ", q7b (a later line) column base " + later);
    }

    /** q8: a call that ends in `)` takes the blanks before the `;` (`q8f( 1 ) ;`) */
    private void q8() {
        Object call = assigned("q8a");
        String text = sliceOf(call);
        if (text == null || !rtrim(text).equals("q8f( 1 )")) {
            note("q8", "unknown", describe(call));
            return;
        }
        note("q8", !text.equals(rtrim(text)) ? "true" : "false", describe(call));
    }

    /** q9: a do/while has no start (it has an end, which is before the closing parenthesis or not: in the evidence) */
    private void q9() {
        Object node = statementOf("DoWhileStatement", "q9w");
        int start = position(node, "start");
        int end = position(node, "end");
        int paren = source.indexOf(')', offsetOf("while ( q9w"));
        parts.put("q9End", end < 0 ? "none" : end < paren ? "before-paren" : end == paren ? "at-paren" : "after-paren");
        note("q9", !Ast.isStruct(node) ? "unknown" : start < 0 ? "true" : "false", describe(node) + " (the closing parenthesis is at " + paren + ")");
    }

    /** q10: the parts of a `var` declaration have no position (the member expression itself, its scope and its name are three findings) */
    private void q10() {
        Object member = memberOf("q10v");
        Object[][] checks = {{"q10Member", member}, {"q10Object", Ast.get(member, "object")}, {"q10Property", Ast.get(member, "property")}};
        List<String> states = new ArrayList<>();
        List<String> shown = new ArrayList<>();
        for (Object[] check : checks) {
            String state = !Ast.isStruct(check[1]) ? "unknown" : position(check[1], "start") < 0 ? "true" : "false";
            parts.put((String) check[0], state);
            states.add(state);
            shown.add(check[0] + " " + describe(check[1]));
        }
        note("q10", combine(states), String.join("; ", shown));
    }

    /**
     * q11: the {@code else if} arm is a positioned IfStatement that starts at its {@code else} and ends where the whole chain ends (the outer statement and
     * the alternate end at the same offset). An arm with no position at all is not this quirk (it is q4's), a positioned arm that starts at its {@code if} or
     * ends at its own end neither.
     */
    private void q11() {
        Object outer = statementOf("IfStatement", "q11a");
        Object alternate = Ast.get(outer, "alternate");
        if (!Ast.isStruct(outer) || !Ast.isType(alternate, "IfStatement")) {
            note("q11", "unknown", describe(outer) + "; alternate " + describe(alternate));
            return;
        }
        int elseAt = offsetOf("else if ( q11b");
        int start = position(alternate, "start");
        int end = position(alternate, "end");
        int chainEnd = position(outer, "end");
        parts.put("q11Start", start < 0 ? "none" : start == elseAt ? "else" : start > elseAt ? "after-else" : "before-else");
        parts.put("q11End", end < 0 ? "none" : chainEnd < 0 ? "unknown" : end == chainEnd ? "chain" : "own");
        String state = start < 0 ? "false" : chainEnd < 0 ? "unknown" : start == elseAt && end == chainEnd ? "true" : "false";
        note("q11", state, "outer " + describe(outer) + ", alternate " + describe(alternate) + " (the else is at " + elseAt + ")");
    }

    /**
     * q12: a unary plus makes no node: in {@code x = +y} the operand is the only node of {@code +y}, its extent starts after the plus, and the enclosing node
     * (the assignment) starts before it. A node that starts at the plus (Lucee's UnaryExpression) is not this quirk.
     */
    private void q12() {
        Object assignment = assignment("q12a");
        Object operand = Ast.get(assignment, "right");
        int plus = offsetOf("+q12y");
        int start = position(operand, "start");
        int outerStart = position(assignment, "start");
        String state = "unknown";
        if (start >= 0 && outerStart >= 0 && hasSlice(operand)) {
            if (start == plus) {
                state = "false";
            } else if (start > plus && outerStart < plus && rtrim(sliceOf(operand)).equals("q12y")) {
                state = "true";
            }
        }
        note("q12", state, "the right side " + describe(operand) + ", the assignment " + describe(assignment) + " (the plus is at " + plus + ")");
    }

    /**
     * q13: a script-form tag ({@code lock name="q13n" { ... }}) is lowered to synthetic nodes that all carry the extent of the whole tag: true only when two
     * nodes of different types, one inside the other, both read the whole tag. A tag node that covers the tag while its children (the body's statements) are
     * positioned inside it is not sharing: false; unknown when no node covers the tag or the body's statement is missing.
     */
    private void q13() {
        String tag = "lock name=\"q13n\" { q13x = 1; }";
        int at = offsetOf(tag);
        Object body = assignment("q13x");
        List<Object> sharing = new ArrayList<>();
        boolean nested = false;
        for (Item item : nodes) {
            if (coversTag(item.node, at, tag)) {
                sharing.add(item.node);
                if (item.parent != null && coversTag(item.parent, at, tag) && !Ast.typeOf(item.parent).equals(Ast.typeOf(item.node))) {
                    nested = true;
                }
            }
        }
        StringBuilder shown = new StringBuilder("body " + describe(body) + "; the tag is " + at + "-" + (at + tag.length()) + ", nodes reading all of it:");
        List<String> types = new ArrayList<>();
        for (Object node : sharing) {
            types.add(Ast.typeOf(node));
        }
        shown.append(sharing.isEmpty() ? " none" : " " + String.join(", ", types));
        List<String> inside = new ArrayList<>();
        int bodyStart = position(body, "start");
        int bodyEnd = position(body, "end");
        int others = 0; // nodes of the tag that are not the body statement or part of it
        for (Item item : nodes) {
            int s = position(item.node, "start");
            if (s >= at && s < at + tag.length()) {
                if (inside.size() < 8) {
                    inside.add(describe(item.node));
                }
                if (s < bodyStart || s >= bodyEnd) {
                    others++;
                }
            }
        }
        shown.append("; starting inside it: ").append(String.join(", ", inside));
        parts.put("q13Sharing", String.valueOf(sharing.size()));
        String state = "unknown";
        if (bodyStart >= 0 && (!sharing.isEmpty() || others > 0)) {
            state = nested ? "true" : bodyStart > at ? "false" : "unknown";
        }
        note("q13", state, shown.toString());
    }

    /**
     * q14: the brackets of a parenthesised operand are not in the extent of the enclosing binary expression: in {@code x - ( y * z )} the binary ends before
     * the closing bracket, in {@code ( y * z ) + 1} it starts after the opening one. True when either shape drops its bracket; false when both are inside;
     * unknown when a node is missing, has no position, or reads something else than the operands (e.g. starts before the bracket: not told).
     */
    private void q14() {
        List<String> states = new ArrayList<>();
        List<String> shown = new ArrayList<>();
        Object last = assigned("q14a"); // x - ( y * z ): the last operand is the bracketed one
        int close = source.indexOf(')', Math.max(0, offsetOf("( q14y * q14z );")));
        String state = "unknown";
        if (hasSlice(last) && close >= 0) {
            int end = position(last, "start") + rtrim(sliceOf(last)).length();
            state = end > close ? "false" : end > offsetOf("q14z") ? "true" : "unknown";
        }
        parts.put("q14Last", state);
        states.add(state);
        shown.add("q14Last " + describe(last) + " (the closing bracket is at " + close + ")");
        Object first = assigned("q14b"); // ( y * z ) + 1: the first operand is the bracketed one
        int open = offsetOf("( q14y * q14z ) + 1");
        state = "unknown";
        if (hasSlice(first) && open >= 0) {
            int start = position(first, "start");
            state = start == open ? "false" : start > open && start <= source.indexOf("q14y", open) ? "true" : "unknown";
        }
        parts.put("q14First", state);
        states.add(state);
        shown.add("q14First " + describe(first) + " (the opening bracket is at " + open + ")");
        note("q14", combine(states), String.join("; ", shown));
    }

    /**
     * q15: the number inside the brackets of a member access is a StringLiteral node, not a numeric literal ({@code x[ 1 ]}, {@code y = x[ 2 ]}): a consumer
     * that matches NumberLiteral misses array indexes. True when the property node of a bracket access of a number is a StringLiteral whose text is a
     * number (trailing blanks allowed); false when it is a numeric literal node (its type has "Number" or "Numeric" in it); unknown when the node is missing, has no
     * position, or has another type (an identifier, an unpositioned node). The controls {@code x[ "k" ]} (a real string) and {@code x[ i ]} (an identifier) are
     * in "parts" (q15String, q15Identifier) and cannot make the word true: only a number's text does.
     */
    private void q15() {
        List<String> states = new ArrayList<>();
        List<String> shown = new ArrayList<>();
        Object[][] checks = {{"q15Left", assignment("q15a") == null ? null : Ast.get(assignment("q15a"), "left")}, {"q15Right", assigned("q15b")}};
        for (Object[] check : checks) {
            Object property = Ast.get(check[1], "property");
            String type = Ast.typeOf(property);
            String text = hasSlice(property) ? rtrim(sliceOf(property)) : null;
            String state = "unknown";
            if (text != null && !text.isEmpty()) {
                if (type.equals("StringLiteral") && text.matches("[0-9]+")) {
                    state = "true";
                } else if (type.contains("Number") || type.contains("Numeric")) {
                    state = "false";
                }
            }
            parts.put((String) check[0], state);
            states.add(state);
            shown.add(check[0] + " " + describe(check[1]) + ", index " + describe(property));
        }
        Object[][] controls = {{"q15String", assigned("q15c")}, {"q15Identifier", assigned("q15d")}};
        for (Object[] control : controls) {
            Object property = Ast.get(control[1], "property");
            String text = hasSlice(property) ? rtrim(sliceOf(property)) : null;
            parts.put((String) control[0], text == null ? "unknown" : Ast.typeOf(property) + (text.matches("[0-9]+") ? " (a number)" : ""));
            shown.add(control[0] + " " + describe(property));
        }
        note("q15", combine(states), String.join("; ", shown));
    }

    /** whether a node reads the whole tag (the blanks after it do not count) */
    private boolean coversTag(Object node, int at, String tag) {
        return hasSlice(node) && position(node, "start") == at && rtrim(sliceOf(node)).equals(tag);
    }

    /** the base of the column of a node: its column minus where it is on its line (0 when the columns count from 0, 1 from 1), -1 when it cannot be said */
    private int baseOf(Object node) {
        Object start = Ast.get(node, "start");
        if (!Ast.isStruct(start) || Ast.intOf(start, "line") < 1 || Ast.intOf(start, "column") < 0 || Ast.intOf(start, "offset") < 0) {
            return -1;
        }
        int lineStart = 0;
        for (int i = 1; i < Ast.intOf(start, "line"); i++) {
            int newline = source.indexOf('\n', lineStart);
            if (newline < 0) {
                return -1;
            }
            lineStart = newline + 1;
        }
        return Ast.intOf(start, "column") - (Ast.intOf(start, "offset") - lineStart);
    }

    // ---- finding the nodes

    /** the nodes of the tree, in pre-order, each with its parent node and its depth */
    private void collect(Object node, Object parent, int depth) {
        if (node instanceof Map) {
            Object owner = parent;
            if (!Ast.typeOf(node).isEmpty()) {
                nodes.add(new Item(node, parent, depth));
                owner = node;
            }
            for (Object child : ((Map<?, ?>) node).values()) {
                if (child instanceof Map || child instanceof List) {
                    collect(child, owner, depth + 1);
                }
            }
        } else if (node instanceof List) {
            for (Object child : (List<?>) node) {
                if (child instanceof Map || child instanceof List) {
                    collect(child, parent, depth);
                }
            }
        }
    }

    private static String name(Object node) {
        return Ast.text(node, "name", "");
    }

    private Object identifier(String marker) {
        for (Item item : nodes) {
            if (isNamed(item.node, marker)) {
                return item.node;
            }
        }
        return null;
    }

    /**
     * Whether a node is the variable written as marker: an Identifier that has the name (astFromPath), or, where the tree carries no names (the
     * compiler's: a variable is a MemberExpression with a position only), an Identifier or MemberExpression that starts where the marker is in the text
     * and begins with it. The first spelling of a marker in the probe is the variable.
     */
    private boolean isNamed(Object node, String marker) {
        boolean identifier = Ast.isType(node, "Identifier");
        if (identifier && marker.equalsIgnoreCase(name(node))) {
            return true;
        }
        if ((identifier || Ast.isType(node, "MemberExpression")) && hasSlice(node) && position(node, "start") == offsetOf(marker)) {
            return sliceOf(node).regionMatches(true, 0, marker, 0, marker.length());
        }
        return false;
    }

    /** the right side of the assignment `marker = ...` */
    private Object assigned(String marker) {
        return Ast.get(assignment(marker), "right");
    }

    /** the assignment `marker = ...` */
    private Object assignment(String marker) {
        for (Item item : nodes) {
            if (Ast.isType(item.node, "AssignmentExpression") && isNamed(Ast.get(item.node, "left"), marker) && Ast.isStruct(Ast.get(item.node, "right"))) {
                return item.node;
            }
        }
        return null;
    }

    /** the callee of the call `marker( ... )` */
    private Object calleeOf(String marker) {
        for (Item item : nodes) {
            Object callee = Ast.get(item.node, "callee");
            if (Ast.isType(item.node, "CallExpression") && Ast.isStruct(callee) && marker.equalsIgnoreCase(name(callee))) {
                return callee;
            }
        }
        return null;
    }

    /** the member expression `var marker`: its property is the marker */
    private Object memberOf(String marker) {
        for (Item item : nodes) {
            Object property = Ast.get(item.node, "property");
            if (Ast.isType(item.node, "MemberExpression") && ((Ast.isStruct(property) && marker.equalsIgnoreCase(name(property))) || (hasSlice(item.node) && sliceOf(item.node).regionMatches(true, 0, "var " + marker, 0, 4 + marker.length())))) {
                return item.node;
            }
        }
        return null;
    }

    /** the innermost statement of a type that holds an identifier named marker */
    private Object statementOf(String type, String marker) {
        Item best = null;
        for (Item item : nodes) {
            if (Ast.isType(item.node, type) && (best == null || item.depth > best.depth) && holds(item.node, marker)) {
                best = item;
            }
        }
        return best == null ? null : best.node;
    }

    private boolean holds(Object node, String marker) {
        if (node instanceof Map) {
            if (isNamed(node, marker)) {
                return true;
            }
            for (Object child : ((Map<?, ?>) node).values()) {
                if ((child instanceof Map || child instanceof List) && holds(child, marker)) {
                    return true;
                }
            }
        } else if (node instanceof List) {
            for (Object child : (List<?>) node) {
                if ((child instanceof Map || child instanceof List) && holds(child, marker)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** the first node of a type at or under a node */
    private static Object firstOf(Object under, String type) {
        if (Ast.isType(under, type)) {
            return under;
        }
        Iterable<?> children = under instanceof Map ? ((Map<?, ?>) under).values() : under instanceof List ? (List<?>) under : new ArrayList<Object>();
        for (Object child : children) {
            if (child instanceof Map || child instanceof List) {
                Object found = firstOf(child, type);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    // ---- reading positions and text

    /** the 0-based offset of a spelling in the probe's text */
    private int offsetOf(String text) {
        return source.indexOf(text);
    }

    /** an offset of a node ("start" or "end"), -1 when it has none */
    private static int position(Object node, String which) {
        Object point = Ast.get(node, which);
        return Ast.isStruct(point) ? Ast.intOf(point, "offset") : -1;
    }

    private boolean hasSlice(Object node) {
        int s = position(node, "start");
        int e = position(node, "end");
        return s >= 0 && e >= s && e <= source.length();
    }

    /** the text a node spans, null when it has no start and end inside the source */
    private String sliceOf(Object node) {
        return hasSlice(node) ? source.substring(position(node, "start"), position(node, "end")) : null;
    }

    /** "Type start-end [text]" for the evidence; blanks are shown as _ and newlines as \n */
    private String describe(Object node) {
        if (!Ast.isStruct(node)) {
            return "(no node)";
        }
        int s = position(node, "start");
        int e = position(node, "end");
        String text = hasSlice(node) ? " [" + source.substring(s, e).replace(" ", "_").replace("\n", "\\n") + "]" : "";
        return Ast.typeOf(node) + " " + (s >= 0 ? String.valueOf(s) : "-") + "-" + (e >= 0 ? String.valueOf(e) : "-") + text;
    }

    private static String rtrim(String text) {
        int end = text.length();
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }

    // ---- the answer

    private void note(String quirk, String state, String shown) {
        found.put(quirk, state);
        evidence.put(quirk, shown);
    }

    /** one state out of the states of the parts: present when any is, absent when all are, unknown otherwise */
    private static String combine(List<String> states) {
        if (states.contains("true")) {
            return "true";
        }
        for (String state : states) {
            if (!state.equals("false")) {
                return "unknown";
            }
        }
        return "false";
    }
}
