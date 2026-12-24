package lucee.transformer.bytecode;

import java.util.List;

/** Stands for the type of the engine of that name. */
public interface Body extends Statement {
    List<Statement> getStatements();
}
