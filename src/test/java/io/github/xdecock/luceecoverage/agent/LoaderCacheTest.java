package io.github.xdecock.luceecoverage.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.net.URL;
import java.net.URLClassLoader;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

class LoaderCacheTest {

    @Test
    void aValueIsMadeOncePerLoaderAndKept() {
        LoaderCache<Object> cache = new LoaderCache<>(value -> null); // the test holds the values
        AtomicInteger made = new AtomicInteger();
        ClassLoader a = new URLClassLoader(new URL[0]);
        ClassLoader b = new URLClassLoader(new URL[0]);

        Object first = cache.computeIfAbsent(a, l -> {
            made.incrementAndGet();
            return new Object();
        });
        assertSame(first, cache.computeIfAbsent(a, l -> new Object()));
        assertSame(first, cache.get(a));
        assertNull(cache.get(b));
        cache.put(b, "b");
        assertEquals("b", cache.get(b));
        assertEquals(1, made.get());
        assertEquals(2, cache.size());
        cache.clear();
        assertNull(cache.get(a));
    }
}
