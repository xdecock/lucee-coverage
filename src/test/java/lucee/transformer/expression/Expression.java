package lucee.transformer.expression;

import lucee.transformer.bytecode.Fakes;

/** Stands for the type of the engine of that name. */
public interface Expression {
    Fakes.Position getStart();

    Fakes.Position getEnd();
}
