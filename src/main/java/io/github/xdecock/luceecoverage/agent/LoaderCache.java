package io.github.xdecock.luceecoverage.agent;

import java.lang.ref.SoftReference;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Function;

/**
 * What the agent keeps for each class loader it meets (Lucee's, one per engine, replaced when the engine restarts): the loader is a weak key, so a
 * loader that nothing else uses can go. The value is held softly: what is kept (a class, a method, a constructor) refers to the loader, and a
 * strong value would keep its own key alive. A value dropped under memory pressure is made again by the next call.
 */
final class LoaderCache<V> {

    private final Map<ClassLoader, SoftReference<V>> map = new WeakHashMap<>();

    synchronized V get(ClassLoader loader) {
        SoftReference<V> held = map.get(loader);
        return held == null ? null : held.get();
    }

    synchronized void put(ClassLoader loader, V value) {
        map.put(loader, new SoftReference<>(value));
    }

    /** The value of the loader, made by {@code make} (under the lock of this cache) when there is none. */
    synchronized V computeIfAbsent(ClassLoader loader, Function<ClassLoader, V> make) {
        V value = get(loader);
        if (value == null) {
            value = make.apply(loader);
            put(loader, value);
        }
        return value;
    }

    synchronized void clear() {
        map.clear();
    }

    synchronized int size() {
        return map.size();
    }
}
