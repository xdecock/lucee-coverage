package lucee.runtime.engine;

import java.util.Map;

import lucee.runtime.PageContext;

public interface ExecutionLog {
    void init(PageContext pc, Map<String, String> arguments);

    void start(int position, String id);

    void end(int position, String id);

    void release();
}
