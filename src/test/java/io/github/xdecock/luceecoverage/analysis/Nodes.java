package io.github.xdecock.luceecoverage.analysis;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Builds the AST by hand, in the shape Lucee's astFromPath gives (maps, lists, strings): node("IfStatement", "test", ..., "consequent", ...). */
final class Nodes {

    private Nodes() {
    }

    static Map<String, Object> node(String type, Object... keysAndValues) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("type", type);
        for (int i = 0; i < keysAndValues.length; i += 2) {
            if (keysAndValues[i + 1] != null) {
                node.put((String) keysAndValues[i], keysAndValues[i + 1]);
            }
        }
        return node;
    }

    static Map<String, Object> at(Map<String, Object> node, int line, int column, int offset, int endLine, int endColumn, int endOffset) {
        node.put("start", pos(line, column, offset));
        node.put("end", pos(endLine, endColumn, endOffset));
        return node;
    }

    /** A node that starts at a line and offset (one character wide, on one line). */
    static Map<String, Object> at(Map<String, Object> node, int line, int offset) {
        return at(node, line, offset, offset, line, offset + 1, offset + 1);
    }

    static Map<String, Object> pos(int line, int column, int offset) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("line", line);
        p.put("column", column);
        p.put("offset", offset);
        return p;
    }

    static List<Object> list(Object... items) {
        return new ArrayList<>(Arrays.asList(items));
    }

    static Map<String, Object> block(Object... statements) {
        return node("BlockStatement", "body", list(statements));
    }

    static Map<String, Object> statement(int line, int offset) {
        return at(node("ExpressionStatement", "expression", node("Identifier", "name", "x")), line, offset);
    }

    static Map<String, Object> id(String name, int line, int offset, int length) {
        return at(node("Identifier", "name", name), line, offset, offset, line, offset + length, offset + length);
    }

    static Map<String, Object> program(Object... statements) {
        return node("Program", "body", list(statements));
    }
}
