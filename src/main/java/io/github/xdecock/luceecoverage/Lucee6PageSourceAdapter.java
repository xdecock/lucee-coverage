package io.github.xdecock.luceecoverage;

import lucee.runtime.Page;
import lucee.runtime.PageContext;
import java.lang.reflect.Method;

/**
 * PageSource adapter for Lucee 6.x and 7.x versions using reflection.
 * Uses reflection to avoid compile-time dependency on specific Lucee version.
 */
public class Lucee6PageSourceAdapter implements PageSourceAdapter {

    private final Method getDisplayPathMethod;
    private final Method loadPageMethod;
    private final Class<?> pageSourceClass;

    public Lucee6PageSourceAdapter() {
        try {
            pageSourceClass = Class.forName("lucee.runtime.PageSource");
            getDisplayPathMethod = pageSourceClass.getMethod("getDisplayPath");
            
            // Lucee 6.x and 7.x use loadPage(PageContext, boolean)
            try {
                loadPageMethod = pageSourceClass.getMethod("loadPage", PageContext.class, boolean.class);
            } catch (NoSuchMethodException e) {
                throw new IllegalStateException("Cannot find loadPage(PageContext, boolean) in Lucee 6-7 PageSource", e);
            }
        } catch (ClassNotFoundException | NoSuchMethodException e) {
            throw new IllegalStateException("Failed to initialize Lucee 6-7 PageSource adapter", e);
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
    public Page loadPage(Object source, PageContext pc) throws Exception {
        try {
            return (Page) loadPageMethod.invoke(source, pc, false);
        } catch (ReflectiveOperationException e) {
            throw new Exception("Failed to load page from PageSource", e);
        }
    }
}
