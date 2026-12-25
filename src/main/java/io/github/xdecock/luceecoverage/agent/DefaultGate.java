package io.github.xdecock.luceecoverage.agent;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Tells the evaluation of a default that a call needs from the ones that metadata and dumps make.
 * <p>
 * Lucee evaluates the default of an argument with {@code Page.udfDefaultValue(pc, function, argument, d)} from three places: the metadata of a
 * function ({@code ComponentUtil}, literal defaults only), the dump of a function ({@code UDFUtil}, through {@code UDFImpl.getDefaultValue}, every
 * default), and the call of a function that is missing an argument ({@code UDFImpl.defineArguments} and, from Lucee 7.1, {@code nullOrDefault}, also
 * through {@code UDFImpl.getDefaultValue}). Only the last is an execution. Nothing in the arguments says which: the fourth one, what is returned when
 * the argument has no default, is {@code null} (or Lucee's null object) in the three.
 * <p>
 * The agent therefore patches {@code UDFImpl}: the calls of {@code getDefaultValue(pc, i, d)} that are in {@code defineArguments} and
 * {@code nullOrDefault} go to a method it adds, {@code ud$real}, which passes {@code Constants.EMPTY_OBJECT_ARRAY} as {@code d} and gives the
 * caller its own {@code d} back when that array comes back (the argument has no default). The probes of {@link DefaultProbe} log only when the
 * fourth argument is that array. Only classes of Lucee are named, so the patched class needs nothing of the agent: no loader has to see it.
 * <p>
 * Fail closed: a class that has no such calls, or that is not as expected, is left alone, and {@link DefaultProbe} then writes no probe.
 */
final class DefaultGate {

    static final String CLASS = "lucee/runtime/type/UDFImpl";
    static final String MARKER_OWNER = "lucee/runtime/op/Constants";
    static final String MARKER_FIELD = "EMPTY_OBJECT_ARRAY";
    static final String MARKER_DESC = "[Ljava/lang/Object;";
    private static final String PAGE_CONTEXT = "lucee/runtime/PageContext";
    private static final String GET = "getDefaultValue";
    private static final String GET_DESC = "(L" + PAGE_CONTEXT + ";ILjava/lang/Object;)Ljava/lang/Object;";
    private static final String REAL = "ud$real";

    private DefaultGate() {
    }

    private static boolean realPath(String method) {
        return method.equals("defineArguments") || method.equals("nullOrDefault");
    }

    /** UDFImpl with its real calls gated, or null (and {@code why[0]}) when it is not as expected. */
    static byte[] rewrite(byte[] bytes, String[] why) {
        ClassReader reader = new ClassReader(bytes);
        if (!CLASS.equals(reader.getClassName())) {
            why[0] = "not " + CLASS;
            return null;
        }
        boolean[] declared = {false};
        int[] sites = {0};
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                if (name.equals(GET) && desc.equals(GET_DESC) && (access & (Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT)) == 0) {
                    declared[0] = true;
                }
                if (name.equals(REAL)) {
                    why[0] = REAL + " is already there";
                    sites[0] = -1000;
                }
                if (!realPath(name) || (access & (Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                    return null;
                }
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitMethodInsn(int op, String owner, String n, String d, boolean itf) {
                        if (op == Opcodes.INVOKEVIRTUAL && owner.equals(CLASS) && n.equals(GET) && d.equals(GET_DESC)) {
                            sites[0]++;
                        }
                    }
                };
            }
        }, ClassReader.SKIP_FRAMES | ClassReader.SKIP_DEBUG);
        if (!declared[0] || sites[0] < 1) {
            if (why[0] == null) {
                why[0] = declared[0] ? "no call of getDefaultValue in defineArguments" : "no getDefaultValue(PageContext, int, Object)";
            }
            return null;
        }
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        int[] done = {0};
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                MethodVisitor mv = super.visitMethod(access, name, desc, sig, ex);
                if (mv == null || !realPath(name) || (access & (Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                    return mv;
                }
                return new MethodVisitor(Opcodes.ASM9, mv) {
                    @Override
                    public void visitMethodInsn(int op, String owner, String n, String d, boolean itf) {
                        if (op == Opcodes.INVOKEVIRTUAL && owner.equals(CLASS) && n.equals(GET) && d.equals(GET_DESC)) {
                            super.visitMethodInsn(Opcodes.INVOKEVIRTUAL, CLASS, REAL, GET_DESC, false);
                            done[0]++;
                        } else {
                            super.visitMethodInsn(op, owner, n, d, itf);
                        }
                    }
                };
            }

            @Override
            public void visitEnd() {
                MethodVisitor m = super.visitMethod(Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC, REAL, GET_DESC, null, new String[] {"lucee/runtime/exp/PageException"});
                Label end = new Label();
                m.visitCode();
                m.visitVarInsn(Opcodes.ALOAD, 0);
                m.visitVarInsn(Opcodes.ALOAD, 1);
                m.visitVarInsn(Opcodes.ILOAD, 2);
                m.visitFieldInsn(Opcodes.GETSTATIC, MARKER_OWNER, MARKER_FIELD, MARKER_DESC);
                m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, CLASS, GET, GET_DESC, false);
                m.visitInsn(Opcodes.DUP);
                m.visitFieldInsn(Opcodes.GETSTATIC, MARKER_OWNER, MARKER_FIELD, MARKER_DESC);
                m.visitJumpInsn(Opcodes.IF_ACMPNE, end);
                m.visitInsn(Opcodes.POP);
                m.visitVarInsn(Opcodes.ALOAD, 3);
                m.visitLabel(end);
                m.visitFrame(Opcodes.F_NEW, 4, new Object[] {CLASS, PAGE_CONTEXT, Opcodes.INTEGER, "java/lang/Object"}, 1, new Object[] {"java/lang/Object"});
                m.visitInsn(Opcodes.ARETURN);
                m.visitMaxs(0, 0);
                m.visitEnd();
                super.visitEnd();
            }
        }, 0);
        if (done[0] != sites[0]) {
            why[0] = "the two passes did not see the same calls";
            return null;
        }
        return writer.toByteArray();
    }
}
