package lucee.transformer.bytecode;

import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** The part of Lucee's BytecodeContext the fake statements of FreshLabelsTest write with: the adapter of the method being generated. */
public class BytecodeContext {
    private final MethodVisitor mv;

    public BytecodeContext(MethodVisitor mv) {
        this.mv = mv;
    }

    public void visitLabel(Label label) {
        mv.visitLabel(label);
    }

    public void nop() {
        mv.visitInsn(Opcodes.NOP);
    }
}
