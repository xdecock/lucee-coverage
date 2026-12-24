package io.github.xdecock.luceecoverage.agent;

import java.util.HashSet;
import java.util.Set;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Finds the methods Lucee 6.0 and later compiles for a {@code ?:} whose left side is not a variable:
 *
 * <pre>
 * private Object el...(PageContext pc) {
 *     try {              // from the first instruction, catches java.lang.Exception, handler H
 *         left
 *         DUP; IFNULL H; ARETURN
 *     }
 *     (unreachable: a GOTO, or what a frame computing writer makes of it)
 * H:  POP; GOTO right    // reached with null on the stack, or with what was thrown
 * </pre>
 *
 * Lucee 5.x compiles no handler (what the left side throws is thrown by the page), so nothing matches there. A {@code try} of the page is
 * in no method of this name and signature, and has not this handler, so it cannot be taken for one.
 */
final class ElvisHandlers {

    private static final String DESCRIPTOR = "(Llucee/runtime/PageContext;)Ljava/lang/Object;";
    static final String CAUGHT = "java/lang/Exception";

    private ElvisHandlers() {
    }

    /** The methods (name and descriptor) of the class that have the shape above. */
    static Set<String> find(ClassReader reader) {
        Set<String> found = new HashSet<>();
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String method, String desc, String sig, String[] ex) {
                if ((access & Opcodes.ACC_PRIVATE) == 0 || (access & (Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0
                        || !method.startsWith("el") || !DESCRIPTOR.equals(desc)) {
                    return null;
                }
                return new Shape(() -> found.add(method + desc));
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return found;
    }

    private static final class Shape extends MethodVisitor {
        private final Runnable matches;
        /** The handlers of the entries that start with the method and catch {@link #CAUGHT}. */
        private final Set<Label> caught = new HashSet<>();
        /** The targets of a {@code DUP; IFNULL target; ARETURN}. */
        private final Set<Label> nullTargets = new HashSet<>();
        /** The labels where a {@code POP; GOTO} starts. */
        private final Set<Label> discards = new HashSet<>();
        private final Set<Label> atStart = new HashSet<>();
        private final Set<Label[]> entries = new HashSet<>();
        /** The labels since the last instruction, and those of the POP that was the last instruction. */
        private Set<Label> here = new HashSet<>();
        private Set<Label> popped = new HashSet<>();
        private boolean started;
        private int previous = -1;
        private Label afterDup;

        Shape(Runnable matches) {
            super(Opcodes.ASM9);
            this.matches = matches;
        }

        private void step(int opcode, Label target) {
            if (opcode == Opcodes.ARETURN && previous == Opcodes.IFNULL && afterDup != null) {
                nullTargets.add(afterDup);
            }
            afterDup = opcode == Opcodes.IFNULL && previous == Opcodes.DUP ? target : null;
            if (opcode == Opcodes.GOTO && previous == Opcodes.POP) {
                discards.addAll(popped);
            }
            popped = opcode == Opcodes.POP ? here : new HashSet<>();
            here = new HashSet<>();
            previous = opcode;
            started = true;
        }

        @Override
        public void visitTryCatchBlock(Label start, Label end, Label handler, String type) {
            if (CAUGHT.equals(type)) {
                entries.add(new Label[] {start, handler});
            }
        }

        @Override
        public void visitLabel(Label label) {
            here.add(label);
            if (!started) {
                atStart.add(label);
            }
        }

        @Override
        public void visitEnd() {
            for (Label[] entry : entries) {
                if (atStart.contains(entry[0])) {
                    caught.add(entry[1]);
                }
            }
            caught.retainAll(nullTargets);
            caught.retainAll(discards);
            if (caught.size() == 1) {
                matches.run();
            }
        }

        @Override
        public void visitInsn(int opcode) {
            step(opcode, null);
        }

        @Override
        public void visitJumpInsn(int opcode, Label label) {
            step(opcode, label);
        }

        @Override
        public void visitIntInsn(int opcode, int operand) {
            step(opcode, null);
        }

        @Override
        public void visitVarInsn(int opcode, int var) {
            step(opcode, null);
        }

        @Override
        public void visitTypeInsn(int opcode, String type) {
            step(opcode, null);
        }

        @Override
        public void visitFieldInsn(int opcode, String owner, String name, String desc) {
            step(opcode, null);
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean itf) {
            step(opcode, null);
        }

        @Override
        public void visitInvokeDynamicInsn(String name, String desc, Handle bootstrap, Object... args) {
            step(Opcodes.INVOKEDYNAMIC, null);
        }

        @Override
        public void visitLdcInsn(Object value) {
            step(Opcodes.LDC, null);
        }

        @Override
        public void visitIincInsn(int var, int increment) {
            step(Opcodes.IINC, null);
        }

        @Override
        public void visitTableSwitchInsn(int min, int max, Label dflt, Label... labels) {
            step(Opcodes.TABLESWITCH, null);
        }

        @Override
        public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] labels) {
            step(Opcodes.LOOKUPSWITCH, null);
        }

        @Override
        public void visitMultiANewArrayInsn(String desc, int dims) {
            step(Opcodes.MULTIANEWARRAY, null);
        }
    }
}
