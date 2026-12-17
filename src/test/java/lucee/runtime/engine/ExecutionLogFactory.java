package lucee.runtime.engine;

import java.util.Map;

public class ExecutionLogFactory {
    public final Class<?> clazz;
    public final Map<String, String> arguments;

    public ExecutionLogFactory(Class<?> clazz, Map<String, String> arguments) {
        this.clazz = clazz;
        this.arguments = arguments;
    }
}
