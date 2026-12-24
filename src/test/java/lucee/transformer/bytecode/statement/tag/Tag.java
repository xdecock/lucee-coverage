package lucee.transformer.bytecode.statement.tag;

import java.util.Map;

import lucee.transformer.bytecode.Body;
import lucee.transformer.bytecode.Statement;

/** Stands for the type of the engine of that name. */
public interface Tag extends Statement {
    Object getTagLibTag();

    String getFullname();

    Map<String, Object> getAttributes();

    Body getBody();
}
