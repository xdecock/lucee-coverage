package io.github.xdecock.luceecoverage;

import lucee.runtime.Page;
import lucee.runtime.PageContext;

/**
 * Version-agnostic adapter for PageSource operations.
 * Lucee's PageSource API changed significantly between versions; this adapter
 * provides a stable interface for the operations LineRecorder needs.
 * All implementations use reflection to avoid compile-time dependencies.
 */
public interface PageSourceAdapter {

    /**
     * Gets the display path of a page source.
     * @param source the page source object
     * @return the display path
     */
    String getDisplayPath(Object source);

    /**
     * Loads the compiled Page class for a page source.
     * @param source the page source object
     * @param pc the page context
     * @return the loaded Page class, or null if loading failed
     * @throws Exception if loading fails
     */
    Page loadPage(Object source, PageContext pc) throws Exception;

    /**
     * Creates the appropriate adapter for the current Lucee version.
     * Uses reflection to detect available APIs and instantiate the right implementation.
     * @return a PageSourceAdapter suitable for the current Lucee version
     * @throws IllegalStateException if no compatible adapter can be found
     */
    static PageSourceAdapter create() {
        // Try Lucee 8.0+ first (lucee.runtime.source.PageSource)
        try {
            Class.forName("lucee.runtime.source.PageSource");
            return new Lucee8PageSourceAdapter();
        } catch (ClassNotFoundException e) {
            // Fallthrough to try older versions
        }

        // Try Lucee 5.3-7.x (lucee.runtime.PageSource)
        // Try Lucee 6.x/7.x first
        try {
            Class.forName("lucee.runtime.PageSource");
            // Could be 5.3, 6.x, or 7.x - they all use lucee.runtime.PageSource
            // Try Lucee 6.x/7.x with loadPage(PageContext, boolean)
            Class<?> pageSourceClass = Class.forName("lucee.runtime.PageSource");
            try {
                pageSourceClass.getMethod("loadPage", PageContext.class, boolean.class);
                return new Lucee6PageSourceAdapter();
            } catch (NoSuchMethodException e) {
                // If loadPage(PageContext, boolean) doesn't exist, might be Lucee 5.3
                return new Lucee5PageSourceAdapter();
            }
        } catch (ClassNotFoundException e) {
            // Fallthrough
        }

        throw new IllegalStateException("No compatible Lucee version found. Supported: 5.3+, 6.x, 7.x, 8.x");
    }
}
