package io.github.xdecock.luceecoverage.agent;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Makes Lucee log the statements of a component's pseudo-constructor and of its {@code static { }} blocks.
 * <p>
 * Lucee writes {@code exeLogStart}/{@code exeLogEnd} around a statement only when {@code ExpressionUtil.doLog(bc)} (and
 * {@code call_Log}, which writes the call) say so, and both ask that the name of the generated method contains "call":
 * {@code StringUtil.indexOfIgnoreCase(methodName, "call") != -1}. The statements of a component outside its functions are
 * emitted in {@code initComponent(PageContext, ComponentImpl, boolean)}, which has no "call" in its name, so they are never
 * logged. Here the test {@code indexOf(name, "call")} becomes {@code indexOf(name, "call") & (name.equals("initComponent") - 1)}:
 * {@code -1} (not found) stays {@code -1} for every other method, and becomes {@code 0} for {@code initComponent}, which then
 * passes the test. The body of a {@code static { }} block is the page method {@code staticConstructor(PageContext, ComponentImpl)}
 * (no "call" in its name either, so never logged), and the same test lets it through: {@code (equals(initComponent) | equals(staticConstructor)) - 1}.
 * Only these two exact names are added: the other methods without "call" (the default values of the arguments, {@code udfDefaultValue*}) stay as they are.
 * There is no jump in the added instructions, so the stack map frames of the class stay valid.
 * <p>
 * The rewrite is all or nothing: {@code doLog} and {@code call_Log} must each hold exactly one
 * {@code ldc "call"} followed at once by a {@code StringUtil.indexOfIgnoreCase*(String, String)I} call. Anything else (a Lucee
 * where the test is written differently) leaves the class as Lucee compiled it: a half-rewritten class would not verify (that
 * is what a rewrite of one of the two sites did on Lucee 6.2, where every page then failed to compile).
 */
final class PseudoConstructor {

    static final String CLASS = "lucee/transformer/bytecode/util/ExpressionUtil";
    private static final String[] METHODS = {"doLog", "call_Log"};
    private static final String STRING_UTIL = "lucee/commons/lang/StringUtil";
    private static final String INDEX_DESC = "(Ljava/lang/String;Ljava/lang/String;)I";
    private static final String COMPONENT_INIT = "initComponent";
    /** the method of the page that holds the body of a {@code static { }} block (PageImpl.writeOutStaticConstructor), run by ComponentImpl.init in the request */
    private static final String STATIC_INIT = "staticConstructor";

    private PseudoConstructor() {
    }

    /** @return the rewritten class, or null when it is not as expected (the reason is in {@code why[0]}) */
    static byte[] rewrite(byte[] bytes, String[] why) {
        ClassReader reader = new ClassReader(bytes);
        int[] found = new int[METHODS.length];
        reader.accept(new Sites(null, found, false), ClassReader.SKIP_FRAMES);
        for (int i = 0; i < METHODS.length; i++) {
            if (found[i] != 1) {
                why[0] = found[i] + " matching site(s) in " + METHODS[i] + " (expected 1)";
                return null;
            }
        }
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        int[] written = new int[METHODS.length];
        reader.accept(new Sites(writer, written, true), 0);
        for (int i = 0; i < METHODS.length; i++) {
            if (written[i] != 1) {
                why[0] = "the second pass found " + written[i] + " site(s) in " + METHODS[i];
                return null;
            }
        }
        return writer.toByteArray();
    }

    /** Counts the sites per method, and rewrites them when {@code rewrite} (the same matching in both passes). */
    private static final class Sites extends ClassVisitor {
        private final int[] counts;
        private final boolean rewrite;

        Sites(ClassVisitor next, int[] counts, boolean rewrite) {
            super(Opcodes.ASM9, next);
            this.counts = counts;
            this.rewrite = rewrite;
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
            MethodVisitor mv = super.visitMethod(access, name, desc, sig, ex);
            for (int i = 0; i < METHODS.length; i++) {
                if (METHODS[i].equals(name)) {
                    int index = i;
                    return new MethodVisitor(Opcodes.ASM9, mv) {
                        private boolean pending; // an ldc "call" was seen and not written yet

                        private void flush() {
                            if (pending) {
                                pending = false;
                                super.visitLdcInsn("call");
                            }
                        }

                        @Override
                        public void visitLdcInsn(Object value) {
                            flush();
                            if ("call".equals(value)) {
                                pending = true;
                            } else {
                                super.visitLdcInsn(value);
                            }
                        }

                        @Override
                        public void visitMethodInsn(int opcode, String owner, String method, String d, boolean itf) {
                            if (pending && opcode == Opcodes.INVOKESTATIC && owner.equals(STRING_UTIL) && method.startsWith("indexOfIgnoreCase") && d.equals(INDEX_DESC)) {
                                pending = false;
                                counts[index]++;
                                if (rewrite && mv != null) {
                                    // stack: name -> ((name.equals("initComponent") | name.equals("staticConstructor")) - 1), name, "call" -> indexOf & (that)
                                    super.visitInsn(Opcodes.DUP);
                                    super.visitLdcInsn(COMPONENT_INIT);
                                    super.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "equals", "(Ljava/lang/Object;)Z", false);
                                    super.visitInsn(Opcodes.SWAP);
                                    super.visitInsn(Opcodes.DUP_X1);
                                    super.visitLdcInsn(STATIC_INIT);
                                    super.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "equals", "(Ljava/lang/Object;)Z", false);
                                    super.visitInsn(Opcodes.IOR);
                                    super.visitInsn(Opcodes.ICONST_1);
                                    super.visitInsn(Opcodes.ISUB);
                                    super.visitInsn(Opcodes.SWAP);
                                    super.visitLdcInsn("call");
                                    super.visitMethodInsn(opcode, owner, method, d, itf);
                                    super.visitInsn(Opcodes.IAND);
                                } else {
                                    super.visitLdcInsn("call");
                                    super.visitMethodInsn(opcode, owner, method, d, itf);
                                }
                                return;
                            }
                            flush();
                            super.visitMethodInsn(opcode, owner, method, d, itf);
                        }

                        // any other instruction (or label, frame, line number) between the ldc and the call: not the shape we know
                        @Override public void visitInsn(int op) { flush(); super.visitInsn(op); }
                        @Override public void visitIntInsn(int op, int operand) { flush(); super.visitIntInsn(op, operand); }
                        @Override public void visitVarInsn(int op, int var) { flush(); super.visitVarInsn(op, var); }
                        @Override public void visitTypeInsn(int op, String type) { flush(); super.visitTypeInsn(op, type); }
                        @Override public void visitFieldInsn(int op, String o, String n, String d) { flush(); super.visitFieldInsn(op, o, n, d); }
                        @Override public void visitInvokeDynamicInsn(String n, String d, org.objectweb.asm.Handle h, Object... a) { flush(); super.visitInvokeDynamicInsn(n, d, h, a); }
                        @Override public void visitJumpInsn(int op, org.objectweb.asm.Label l) { flush(); super.visitJumpInsn(op, l); }
                        @Override public void visitLabel(org.objectweb.asm.Label l) { flush(); super.visitLabel(l); }
                        @Override public void visitIincInsn(int v, int i) { flush(); super.visitIincInsn(v, i); }
                        @Override public void visitTableSwitchInsn(int a, int b, org.objectweb.asm.Label d, org.objectweb.asm.Label... l) { flush(); super.visitTableSwitchInsn(a, b, d, l); }
                        @Override public void visitLookupSwitchInsn(org.objectweb.asm.Label d, int[] k, org.objectweb.asm.Label[] l) { flush(); super.visitLookupSwitchInsn(d, k, l); }
                        @Override public void visitMultiANewArrayInsn(String d, int n) { flush(); super.visitMultiANewArrayInsn(d, n); }
                        @Override public void visitFrame(int t, int nl, Object[] l, int ns, Object[] st) { flush(); super.visitFrame(t, nl, l, ns, st); }
                        @Override public void visitLineNumber(int line, org.objectweb.asm.Label s) { flush(); super.visitLineNumber(line, s); }
                        @Override public void visitEnd() { flush(); super.visitEnd(); }
                    };
                }
            }
            return mv;
        }
    }
}
