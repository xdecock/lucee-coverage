package lucee.transformer.bytecode;

/** Stands for the type of the engine of that name: LegacyTree knows a statement by its interface (see Fakes). */
public interface Statement {
    Fakes.Position getStart();

    Fakes.Position getEnd();
}
