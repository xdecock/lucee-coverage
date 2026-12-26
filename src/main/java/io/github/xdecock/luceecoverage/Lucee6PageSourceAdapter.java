package io.github.xdecock.luceecoverage;

import lucee.runtime.Page;
import lucee.runtime.PageContext;
import lucee.runtime.PageSource;

/**
 * PageSource adapter for Lucee 5.3 through 7.x versions.
 * These versions use the same lucee.runtime.PageSource class with compatible APIs.
 */
public class Lucee6PageSourceAdapter implements PageSourceAdapter {

    @Override
    public String getDisplayPath(Object source) {
        if (source instanceof PageSource) {
            return ((PageSource) source).getDisplayPath();
        }
        throw new IllegalArgumentException("Expected PageSource, got: " + source.getClass().getName());
    }

    @Override
    public Page loadPage(Object source, PageContext pc) throws Exception {
        if (source instanceof PageSource) {
            return ((PageSource) source).loadPage(pc, false);
        }
        throw new IllegalArgumentException("Expected PageSource, got: " + source.getClass().getName());
    }
}
