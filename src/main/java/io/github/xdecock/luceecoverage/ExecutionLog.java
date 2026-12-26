package io.github.xdecock.luceecoverage;

import java.util.Map;

/**
 * Stub interface for Lucee's ExecutionLog (lucee.runtime.engine.ExecutionLog).
 * This exists only for compile-time type safety in the bundle.
 * At runtime, the actual Lucee classes are used.
 * 
 * On Lucee 8+ where ExecutionLog doesn't exist in Lucee,
 * this interface is never loaded because it's in our package.
 */
public interface ExecutionLog {
    void init(Object pageContext, Map<String, String> arguments);
    void release();
    void start(int position, String id);
    void end(int position, String id);
}
