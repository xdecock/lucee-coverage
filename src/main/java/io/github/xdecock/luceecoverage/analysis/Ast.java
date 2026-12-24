package io.github.xdecock.luceecoverage.analysis;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Access to the AST that Lucee 7 gives (a struct of nested structs and arrays: {@code lucee.runtime.util.AstUtil.astFromPath}). {@link #convert}
 * copies it once into plain {@link LinkedHashMap}s and {@link ArrayList}s (keys in the order the struct iterates them, a key that holds
 * null left out), so that the walkers need no Lucee type, and can be tested with a tree built by hand. The accessors mirror what the
 * CFML analysis calls {@code has()}, {@code typeOf()} and {@code lineOf()}: a key counts when it exists with a value.
 */
public final class Ast {

    private Ast() {
    }

    /** A copy of a struct / array / simple value of the engine, as maps, lists and simple values. It iterates: a tree can be very deep. */
    public static Object convert(Object value) {
        Deque<Runnable> todo = new ArrayDeque<>();
        Object copy = shell(value, todo);
        while (!todo.isEmpty()) {
            todo.pop().run();
        }
        return copy;
    }

    // the copy of a value, empty when it is a container: filling it is queued
    private static Object shell(Object value, Deque<Runnable> todo) {
        if (value instanceof Map) {
            Map<?, ?> source = (Map<?, ?>) value;
            Map<String, Object> copy = new LinkedHashMap<>(Math.max(4, source.size() * 2));
            todo.push(() -> {
                for (Map.Entry<?, ?> entry : source.entrySet()) {
                    if (entry.getValue() != null) {
                        copy.put(String.valueOf(entry.getKey()), shell(entry.getValue(), todo));
                    }
                }
            });
            return copy;
        }
        if (value instanceof List) {
            List<?> source = (List<?>) value;
            List<Object> copy = new ArrayList<>(source.size());
            todo.push(() -> {
                for (Object item : source) {
                    copy.add(shell(item, todo));
                }
            });
            return copy;
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object node) {
        return node instanceof Map ? (Map<String, Object>) node : null;
    }

    @SuppressWarnings("unchecked")
    static List<Object> list(Object node) {
        return node instanceof List ? (List<Object>) node : null;
    }

    static List<Object> listOrEmpty(Object node) {
        List<Object> list = list(node);
        return list == null ? Collections.emptyList() : list;
    }

    static boolean isStruct(Object node) {
        return node instanceof Map;
    }

    /** The value of a key, null when the node is not a struct or the key is not there. */
    static Object get(Object node, String key) {
        Map<String, Object> m = map(node);
        return m == null ? null : m.get(key);
    }

    static boolean has(Object node, String key) {
        return get(node, key) != null;
    }

    /** The type of a node, "" when it has none (a parameter's {@code type} is a node, not a string). */
    static String typeOf(Object node) {
        Object type = get(node, "type");
        return type instanceof String ? (String) type : "";
    }

    static boolean isType(Object node, String type) {
        return typeOf(node).equals(type);
    }

    /** The text of a key that holds a simple value; {@code fallback} when it does not. */
    static String text(Object node, String key, String fallback) {
        Object value = get(node, key);
        return value == null || value instanceof Map || value instanceof List ? fallback : String.valueOf(value);
    }

    static boolean isTrue(Object value) {
        return value instanceof Boolean ? (Boolean) value : value != null && "true".equalsIgnoreCase(String.valueOf(value));
    }

    /** The number of a key (a position), or -1 when it is not a number. */
    static int intOf(Object node, String key) {
        Object value = get(node, key);
        return value instanceof Number ? ((Number) value).intValue() : -1;
    }

    /** The line a node starts on, 0 when it has no position. */
    static int lineOf(Object node) {
        Object start = get(node, "start");
        return start instanceof Map && get(start, "line") instanceof Number ? ((Number) get(start, "line")).intValue() : 0;
    }

    static boolean sameKey(String a, String b) {
        return a.equalsIgnoreCase(b);
    }

    /** Whether a key is a position, not a child (CFML compares keys without case). */
    static boolean isPositionKey(String key) {
        return key.equalsIgnoreCase("start") || key.equalsIgnoreCase("end");
    }

    static boolean typeMatches(String type, String... names) {
        for (String name : names) {
            if (type.equals(name)) {
                return true;
            }
        }
        return false;
    }
}
