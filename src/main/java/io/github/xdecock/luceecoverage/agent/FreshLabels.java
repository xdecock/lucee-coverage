package io.github.xdecock.luceecoverage.agent;

import java.util.ArrayList;
import java.util.List;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Makes Lucee's compiler write a fresh jump label every time it writes a statement, which is what lets a page with the execution
 * log on compile when a loop or a {@code try} sits in a {@code finally}.
 * <p>
 * The classes of the statements that hold their jump labels in fields ({@code While}, {@code DoWhile}, {@code For}, {@code ForEach},
 * {@code TryCatchFinally}, the two {@code cftry}s and {@code FlowControlBody}) create them in their constructor and visit them in
 * {@code _writeOut}. Lucee writes the body of a {@code finally} up to three times (after the try, in the handler for an exception,
 * and once more for a jump out of the try), so a statement inside it is written up to three times and its labels are visited up to
 * three times. A label visited twice breaks the chain of basic blocks of ASM's {@code MethodWriter}. Nothing notices while no
 * exception range encloses such a label, but the execution log encloses every statement in a {@code try/finally} range of its own
 * (to write {@code exeLogEnd}): the range of the first copy then leads into the second copy, and {@code visitMaxs} walks off the end of
 * the chain, a {@code NullPointerException}. Without the log the same defect shows as a {@code VerifyError} (a loop in a
 * {@code finally}: "Expecting a stackmap frame at branch target") or as wrong code, silently.
 * <p>
 * Here {@code _writeOut} starts with {@code this.label = new Label()} for each of the label fields of the class, so every writing
 * of the statement uses labels of its own (a {@code break}, a {@code continue} or a {@code retry} in the body asks for the label
 * while the body is written, after that line). Nothing but those assignments is added (no jump), so the stack map frames stay
 * valid. A class that is not as expected (no {@code _writeOut(BytecodeContext)}, no label field, a final one) is left as Lucee
 * compiled it, alone: the others are independent.
 */
final class FreshLabels {

    /** the classes whose statements keep labels in fields: the fields that hold a label are found in the class itself */
    static final String[] CLASSES = {
        "lucee/transformer/bytecode/FlowControlBody",
        "lucee/transformer/bytecode/statement/While",
        "lucee/transformer/bytecode/statement/DoWhile",
        "lucee/transformer/bytecode/statement/For",
        "lucee/transformer/bytecode/statement/ForEach",
        "lucee/transformer/bytecode/statement/TryCatchFinally",
        "lucee/transformer/bytecode/statement/tag/TagTry",
        "lucee/transformer/bytecode/statement/tag/TagTry2",
    };
    private static final String WRITE_OUT = "_writeOut";
    private static final String WRITE_OUT_DESC = "(Llucee/transformer/bytecode/BytecodeContext;)V";

    private FreshLabels() {
    }

    static boolean handles(String name) {
        for (String c : CLASSES) {
            if (c.equals(name)) {
                return true;
            }
        }
        return false;
    }

    /** @return the rewritten class, or null when it is not as expected (the reason is in {@code why[0]}) */
    static byte[] rewrite(byte[] bytes, String[] why) {
        ClassReader reader = new ClassReader(bytes);
        String[] owner = {null};
        List<String[]> fields = new ArrayList<>(); // name, descriptor
        int[] writeOuts = {0};
        boolean[] finalLabel = {false};
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public void visit(int version, int access, String name, String sig, String sup, String[] itf) {
                owner[0] = name;
            }

            @Override
            public org.objectweb.asm.FieldVisitor visitField(int access, String name, String desc, String sig, Object value) {
                if ((access & Opcodes.ACC_STATIC) == 0 && isLabel(desc)) {
                    finalLabel[0] |= (access & Opcodes.ACC_FINAL) != 0;
                    fields.add(new String[] {name, desc});
                }
                return null;
            }

            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                if (name.equals(WRITE_OUT) && desc.equals(WRITE_OUT_DESC) && (access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_STATIC)) == 0) {
                    writeOuts[0]++;
                }
                return null;
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_FRAMES);
        if (fields.isEmpty()) {
            why[0] = "no field holds a label";
            return null;
        }
        if (finalLabel[0]) {
            why[0] = "a label field is final";
            return null;
        }
        if (writeOuts[0] != 1) {
            why[0] = writeOuts[0] + " method(s) " + WRITE_OUT + WRITE_OUT_DESC + " (expected 1)";
            return null;
        }
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                MethodVisitor mv = super.visitMethod(access, name, desc, sig, ex);
                if (!name.equals(WRITE_OUT) || !desc.equals(WRITE_OUT_DESC) || mv == null) {
                    return mv;
                }
                return new MethodVisitor(Opcodes.ASM9, mv) {
                    @Override
                    public void visitCode() {
                        super.visitCode();
                        for (String[] f : fields) {
                            String type = f[1].substring(1, f[1].length() - 1);
                            super.visitVarInsn(Opcodes.ALOAD, 0);
                            super.visitTypeInsn(Opcodes.NEW, type);
                            super.visitInsn(Opcodes.DUP);
                            super.visitMethodInsn(Opcodes.INVOKESPECIAL, type, "<init>", "()V", false);
                            super.visitFieldInsn(Opcodes.PUTFIELD, owner[0], f[0], f[1]);
                        }
                    }
                };
            }
        }, 0);
        return writer.toByteArray();
    }

    /** a field of Lucee's own ASM {@code Label} (whatever package that copy is in: the name ends in {@code /Label;}) */
    private static boolean isLabel(String desc) {
        return desc.startsWith("L") && desc.endsWith("asm/Label;");
    }
}
