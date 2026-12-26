package io.github.xdecock.luceecoverage;

import java.lang.reflect.Method;

/**
 * PageSource adapter for Lucee 8.0+ versions.
 * Lucee 8.0 moved PageSource to lucee.runtime.source.PageSource and changed the API.
 * Uses reflection to avoid compile-time dependency on Lucee 8.0 when building against older versions.
 */
public class Lucee8PageSourceAdapter implements PageSourceAdapter {

    private final Method getDisplayPathMethod;
    private final Method loadPageMethod;
    private final Class<?> pageContextClass;

    public Lucee8PageSourceAdapter() {
        try {
            Class<?> pageSourceClass = Class.forName("lucee.runtime.source.PageSource");
            pageContextClass = Class.forName("lucee.runtime.PageContext");
            
            // Get getDisplayPath() method
            this.getDisplayPathMethod = pageSourceClass.getMethod("getDisplayPath");
            
            // Get loadPage(PageContext, boolean) method
            // In Lucee 8, it might be different, so we try to find it
            Method loadMethod = null;
            try {
                loadMethod = pageSourceClass.getMethod("loadPage", pageContextClass, boolean.class);
            } catch (NoSuchMethodException e) {
                // Try alternative signatures
                try {
                    loadMethod = pageSourceClass.getMethod("loadPage", pageContextClass);
                } catch (NoSuchMethodException e2) {
                    throw new IllegalStateException("Cannot find loadPage method in Lucee 8.0 PageSource", e2);
                }
            }
            this.loadPageMethod = loadMethod;
        } catch (ClassNotFoundException | NoSuchMethodException e) {
            throw new IllegalStateException("Failed to initialize Lucee 8.0 PageSource adapter", e);
        }
    }

    @Override
    public String getDisplayPath(Object source) {
        try {
            return (String) getDisplayPathMethod.invoke(source);
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException("Failed to get display path from PageSource", e);
        }
    }

    @Override
    public Object loadPage(Object source, Object pc) throws Exception {
        try {
            // Try with both parameters first (standard signature)
            try {
                return loadPageMethod.invoke(source, pc, false);
            } catch (IllegalArgumentException e) {
                // If that fails, try with just PageContext
                return loadPageMethod.invoke(source, pc);
            }
        } catch (ReflectiveOperationException e) {
            throw new Exception("Failed to load page from PageSource", e);
        }
    }
}
