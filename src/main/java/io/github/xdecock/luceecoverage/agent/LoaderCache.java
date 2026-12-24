package io.github.xdecock.luceecoverage.agent;

import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * What the agent keeps for each class loader it meets (Lucee's, one per engine, replaced when the engine restarts): the loader is a weak key, so a
 * loader that nothing else uses is collected like any other. What is kept (a class, a method, a constructor) refers to the loader, so the map holds it
 * weakly too: a strong or a soft value would keep its own key alive. What keeps the value is a class of that loader, the value's <em>anchor</em>,
 * through a {@link ClassValue}: the value lasts as long as the class, and goes with the loader. A value without an anchor must be kept by someone
 * else (a constant), or it is made again after a collection.
 */
final class LoaderCache<V> {

    /** anchor class -> what it keeps alive; the set hangs off the class itself, so nothing here reaches the class */
    private static final ClassValue<Set<Object>> KEPT = new ClassValue<>() {
        @Override
        protected Set<Object> computeValue(Class<?> anchor) {
            return ConcurrentHashMap.newKeySet();
        }
    };

    private final Map<ClassLoader, WeakReference<V>> map = new WeakHashMap<>();
    private final Function<V, Class<?>> anchor;

    /** @param anchor a class of the loader the value is for, taken from the value; null when it needs none */
    LoaderCache(Function<V, Class<?>> anchor) {
        this.anchor = anchor;
    }

    synchronized V get(ClassLoader loader) {
        WeakReference<V> held = map.get(loader);
        return held == null ? null : held.get();
    }

    synchronized void put(ClassLoader loader, V value) {
        Class<?> keeper = anchor.apply(value);
        if (keeper != null) {
            KEPT.get(keeper).add(value);
        }
        map.put(loader, new WeakReference<>(value));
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
