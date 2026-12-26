package io.github.xdecock.luceecoverage;

import lucee.runtime.Page;
import lucee.runtime.PageContext;

/**
 * Version-agnostic adapter for PageSource operations.
 * Lucee's PageSource API changed significantly between versions; this adapter
 * provides a stable interface for the operations LineRecorder needs.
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

        // Try Lucee 6.x-7.x (lucee.runtime.PageSource)
        try {
            Class.forName("lucee.runtime.PageSource");
            return new Lucee6PageSourceAdapter();
        } catch (ClassNotFoundException e) {
            // Fallthrough to try older versions
        }

        // Try Lucee 5.x (lucee.runtime.PageSource, same location but different structure)
        try {
            Class.forName("lucee.runtime.PageSource");
            return new Lucee5PageSourceAdapter();
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("No compatible Lucee version found. Supported: 5.3+, 6.x, 7.x, 8.x", e);
        }
    }
}
