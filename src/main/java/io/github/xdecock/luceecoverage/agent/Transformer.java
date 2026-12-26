package io.github.xdecock.luceecoverage.agent;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.function.Consumer;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Makes Lucee behave as if an execution log was configured, by replacing three method bodies:
 * <ul>
 * <li>{@code ConfigImpl.getExecutionLogEnabled()} (and the config classes that override it) returns true, which
 *     makes the compiler emit an {@code exeLogStart} call before every statement;</li>
 * <li>{@code getExecutionLogFactory()} of those classes returns a factory, see {@link Hook#factory};</li>
 * <li>{@code ExecutionLogFactory.getInstance(PageContext)} returns the recorder, see {@link Hook#log}.</li>
 * </ul>
 * ASM here is the agent's own relocated copy: Lucee ships its own ASM, and the two must not meet.
 */
public final class Transformer implements ClassFileTransformer {

    private final boolean expressions;
    private final boolean pseudoConstructor;
    private final boolean freshLabels;
    private final boolean closingText;

    // "off" (the option), "failed" (the class was not as expected: nothing was changed); else the agent rewrites ExpressionUtil when Lucee loads it
    private static volatile boolean pseudoConstructorOff;
    private static volatile boolean pseudoConstructorFailed;
    // the option freshlabels (default on) and whether one of the FreshLabels classes was refused (not as expected: left as Lucee compiled it)
    private static volatile boolean freshLabelsOn;
    private static volatile boolean freshLabelsRefused;

    public Transformer() {
        this(false);
    }

    public Transformer(boolean expressions) {
        this(expressions, true);
    }

    /**
     * @param expressions also count the jumps inside the expressions of every compiled page, see {@link Probes}
     * @param pseudoConstructor also log the statements of a component outside its functions, see {@link PseudoConstructor}
     */
    public Transformer(boolean expressions, boolean pseudoConstructor) {
        this(expressions, pseudoConstructor, true);
    }

    /**
     * @param freshLabels also make Lucee's statements write labels of their own each time they are written, see {@link FreshLabels}
     */
    public Transformer(boolean expressions, boolean pseudoConstructor, boolean freshLabels) {
        this(expressions, pseudoConstructor, freshLabels, true);
    }

    /**
     * @param closingText also give the {@code </} that closes no CFML tag its position, see {@link ClosingText}
     */
    public Transformer(boolean expressions, boolean pseudoConstructor, boolean freshLabels, boolean closingText) {
        this.expressions = expressions;
        this.pseudoConstructor = pseudoConstructor;
        this.freshLabels = freshLabels;
        this.closingText = closingText;
        pseudoConstructorOff = !pseudoConstructor;
        pseudoConstructorFailed = false;
        freshLabelsOn = freshLabels;
        freshLabelsRefused = false;
        if (expressions) {
            Probes.enable();
        }
    }

    /**
     * Whether the statements of a component outside its functions are logged by this agent: false when the option
     * {@code pseudoconstructor=off} was given and when Lucee's {@code ExpressionUtil} was not as expected (so left alone), true
     * otherwise, which before Lucee loads that class (it does when it compiles its first page) is the intention, not yet a fact.
     */
    public static boolean pseudoConstructorLogged() {
        return !pseudoConstructorOff && !pseudoConstructorFailed;
    }

    /**
     * Whether the agent's fresh-labels rewrite ({@link FreshLabels}) is in effect, which is what lets a loop or a {@code try} in a
     * {@code finally} compile on Lucee 5.3 to 6.0 with the execution log on: false when the option {@code freshlabels=off} was given and
     * once one of the statement classes was refused (not of the expected shape, so left as Lucee compiled it); true otherwise. Lucee loads
     * those classes lazily, at its first page compile, so before that this is the intention, not yet a fact (the same as
     * {@link #pseudoConstructorLogged()}): it can turn from true to false later, once, never back. It feeds the quirk word
     * {@code log-compile-failure}.
     */
    public static boolean freshLabelsActive() {
        return freshLabelsOn && !freshLabelsRefused;
    }

    private static final String FACTORY = "lucee/runtime/engine/ExecutionLogFactory";
    private static final String CFML_TRANSFORMER = "lucee/transformer/cfml/tag/CFMLTransformer";
    private static final String PAGE_SOURCE = "Llucee/runtime/PageSource;";
    private static final String HOOK = "io/github/xdecock/luceecoverage/agent/Hook";

    /**
     * Emits {@code Hook.<method>(args)} and leaves its result on the stack. A plain invokestatic would fail: Lucee's
     * OSGi class loaders do not delegate to the boot classpath for our package, so the class is found by name in the boot
     * loader and called by reflection (twice per request at most: the statements go through the Hook's own proxy).
     * Hook's methods take Object parameters so that no signature mentions a Lucee type.
     */
    @SafeVarargs
    private static void callHook(MethodVisitor mv, String method, Consumer<MethodVisitor>... args) {
        mv.visitLdcInsn(HOOK.replace('/', '.'));
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitInsn(Opcodes.ACONST_NULL);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Class", "forName", "(Ljava/lang/String;ZLjava/lang/ClassLoader;)Ljava/lang/Class;", false);
        mv.visitLdcInsn(method);
        mv.visitIntInsn(Opcodes.BIPUSH, args.length);
        mv.visitTypeInsn(Opcodes.ANEWARRAY, "java/lang/Class");
        for (int i = 0; i < args.length; i++) {
            mv.visitInsn(Opcodes.DUP);
            mv.visitIntInsn(Opcodes.BIPUSH, i);
            mv.visitLdcInsn(Type.getType(Object.class));
            mv.visitInsn(Opcodes.AASTORE);
        }
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Class", "getMethod", "(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;", false);
        mv.visitInsn(Opcodes.ACONST_NULL);
        mv.visitIntInsn(Opcodes.BIPUSH, args.length);
        mv.visitTypeInsn(Opcodes.ANEWARRAY, "java/lang/Object");
        for (int i = 0; i < args.length; i++) {
            mv.visitInsn(Opcodes.DUP);
            mv.visitIntInsn(Opcodes.BIPUSH, i);
            args[i].accept(mv);
            mv.visitInsn(Opcodes.AASTORE);
        }
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/reflect/Method", "invoke", "(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;", false);
    }

    private static void ownLoader(MethodVisitor mv, String className) {
        mv.visitLdcInsn(Type.getObjectType(className));
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Class", "getClassLoader", "()Ljava/lang/ClassLoader;", false);
    }

    /**
     * In a method of Lucee's CFML transformer that gets the page being compiled, the answer of
     * {@code getExecutionLogEnabled()} (which decides whether that page gets the {@code exeLogStart} calls) is combined
     * with {@link Hook#accept}: a page the include and exclude folders leave out is compiled without them, so it costs nothing
     * to run and nothing to compile. Methods without a page source (an evaluate(), say) keep the global answer.
     */
    private static MethodVisitor perPage(MethodVisitor mv, int access, String desc, boolean[] changed) {
        int local = (access & Opcodes.ACC_STATIC) != 0 ? 0 : 1;
        int pageSource = -1;
        for (Type type : Type.getArgumentTypes(desc)) {
            if (pageSource < 0 && type.getDescriptor().equals(PAGE_SOURCE)) {
                pageSource = local;
            }
            local += type.getSize();
        }
        if (pageSource < 0) {
            return mv;
        }
        final int source = pageSource;
        return new MethodVisitor(Opcodes.ASM9, mv) {
            @Override
            public void visitMethodInsn(int opcode, String owner, String method, String descriptor, boolean itf) {
                super.visitMethodInsn(opcode, owner, method, descriptor, itf);
                if (method.equals("getExecutionLogEnabled") && descriptor.equals("()Z")) {
                    callHook(this, "accept", m -> m.visitVarInsn(Opcodes.ALOAD, source), m -> ownLoader(m, CFML_TRANSFORMER));
                    visitTypeInsn(Opcodes.CHECKCAST, "java/lang/Boolean");
                    visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Boolean", "booleanValue", "()Z", false);
                    visitInsn(Opcodes.IAND);
                    changed[0] = true;
                }
            }
        };
    }

    @Override
    public byte[] transform(ClassLoader loader, String name, Class<?> redefined, ProtectionDomain domain, byte[] bytes) {
        if (name != null && loader != null && name.contains("$cf")) {
            if (expressions && Hook.isLeftOut(name.replace('/', '.'))) {
                Probes.discard(loader, name.replace('/', '.')); // what an earlier definition of the class had
                DefaultProbe.forget(loader, name);
                return null;
            }
            byte[] defaults = DefaultProbe.enabled() ? DefaultProbe.rewrite(loader, name, bytes) : null;
            byte[] current = defaults != null ? defaults : bytes;
            byte[] probed = expressions ? probe(loader, name, current) : null;
            return probed != null ? probed : defaults;
        }
        if (DefaultGate.CLASS.equals(name)) {
            return DefaultProbe.enabled() ? gateDefaults(bytes) : null;
        }
        if (pseudoConstructor && PseudoConstructor.CLASS.equals(name)) {
            return logPseudoConstructor(bytes);
        }
        if (freshLabels && name != null && FreshLabels.handles(name)) {
            return freshLabels(name, bytes);
        }
        byte[] positioned = closingText && CFML_TRANSFORMER.equals(name) ? positionClosingText(bytes) : null;
        if (positioned != null) {
            bytes = positioned;
        }
        if (name == null || !(name.startsWith("lucee/runtime/config/") || name.equals(FACTORY) || name.equals(CFML_TRANSFORMER))) {
            return null;
        }
        try {
            ClassReader reader = new ClassReader(bytes);
            if ((reader.getAccess() & Opcodes.ACC_INTERFACE) != 0) {
                return null;
            }
            boolean[] changed = {false};
            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
                @Override
                public MethodVisitor visitMethod(int access, String method, String desc, String sig, String[] ex) {
                    boolean concrete = (access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == 0;
                    if (!concrete) {
                        return super.visitMethod(access, method, desc, sig, ex);
                    }
                    if (name.equals(CFML_TRANSFORMER)) {
                        return perPage(super.visitMethod(access, method, desc, sig, ex), access, desc, changed);
                    }
                    if (method.equals("getExecutionLogEnabled") && desc.equals("()Z")) {
                        MethodVisitor mv = super.visitMethod(access, method, desc, sig, ex);
                        mv.visitCode();
                        mv.visitInsn(Opcodes.ICONST_1);
                        mv.visitInsn(Opcodes.IRETURN);
                        mv.visitMaxs(0, 0);
                        mv.visitEnd();
                        changed[0] = true;
                        return null;
                    }
                    if (method.equals("getExecutionLogFactory") && desc.equals("()L" + FACTORY + ";")) {
                        MethodVisitor mv = super.visitMethod(access, method, desc, sig, ex);
                        mv.visitCode();
                        callHook(mv, "factory", m -> ownLoader(m, name));
                        mv.visitTypeInsn(Opcodes.CHECKCAST, FACTORY);
                        mv.visitInsn(Opcodes.ARETURN);
                        mv.visitMaxs(0, 0);
                        mv.visitEnd();
                        changed[0] = true;
                        return null;
                    }
                    if (name.equals(FACTORY) && method.equals("getInstance") && desc.equals("(Llucee/runtime/PageContext;)Llucee/runtime/engine/ExecutionLog;")) {
                        MethodVisitor mv = super.visitMethod(access, method, desc, sig, ex);
                        mv.visitCode();
                        callHook(mv, "log", m -> m.visitVarInsn(Opcodes.ALOAD, 1), m -> ownLoader(m, name));
                        mv.visitTypeInsn(Opcodes.CHECKCAST, "lucee/runtime/engine/ExecutionLog");
                        mv.visitInsn(Opcodes.ARETURN);
                        mv.visitMaxs(0, 0);
                        mv.visitEnd();
                        changed[0] = true;
                        return null;
                    }
                    return super.visitMethod(access, method, desc, sig, ex);
                }
            }, 0);
            return changed[0] ? writer.toByteArray() : positioned;
        } catch (Throwable t) {
            // A broken transformer must not stop Lucee from starting: it would only lose the coverage.
            System.err.println("lucee-coverage agent: cannot transform " + name + ": " + t);
            return null;
        }
    }

    private static byte[] positionClosingText(byte[] bytes) {
        String[] why = {null};
        try {
            byte[] changed = ClosingText.rewrite(bytes, why);
            if (changed != null) {
                return changed;
            }
        } catch (Throwable t) {
            why[0] = String.valueOf(t);
        }
        System.err.println("lucee-coverage agent: a text that starts with </ may have no line: " + CFML_TRANSFORMER + " is not as expected (" + why[0] + "), left unchanged");
        return null;
    }

    private static byte[] gateDefaults(byte[] bytes) {
        String[] why = {null};
        try {
            byte[] changed = DefaultGate.rewrite(bytes, why);
            if (changed != null) {
                DefaultProbe.gate(true);
                return changed;
            }
        } catch (Throwable t) {
            why[0] = String.valueOf(t);
        }
        DefaultProbe.gate(false);
        System.err.println("lucee-coverage agent: the defaults of the arguments will not be logged: " + DefaultGate.CLASS + " is not as expected (" + why[0] + "), left unchanged");
        return null;
    }

    private static byte[] freshLabels(String name, byte[] bytes) {
        String[] why = {null};
        try {
            byte[] changed = FreshLabels.rewrite(bytes, why);
            if (changed != null) {
                return changed;
            }
        } catch (Throwable t) {
            why[0] = String.valueOf(t);
        }
        freshLabelsRefused = true;
        System.err.println("lucee-coverage agent: " + name + " is not as expected (" + why[0] + "), left unchanged: a loop or a try in a finally of a page may fail to compile");
        return null;
    }

    private static byte[] logPseudoConstructor(byte[] bytes) {
        String[] why = {null};
        try {
            byte[] changed = PseudoConstructor.rewrite(bytes, why);
            if (changed != null) {
                return changed;
            }
        } catch (Throwable t) {
            why[0] = String.valueOf(t);
        }
        if (!pseudoConstructorFailed) {
            System.err.println("lucee-coverage agent: the statements of a component outside its functions and of its static blocks will not be logged: "
                + PseudoConstructor.CLASS + " is not as expected (" + why[0] + "), left unchanged");
        }
        pseudoConstructorFailed = true;
        return null;
    }

    private static final String PROBES = "io/github/xdecock/luceecoverage/agent/Probes";

    /**
     * Writes, before each conditional jump of a page class, a call to {@link Probes} with a copy of the jump's operands.
     * In the method of a {@code ?:} that catches what its left side throws (see {@link ElvisHandlers}), the right arm is counted where
     * the right side starts instead of on the null test. Nothing else changes, so the stack map frames stay valid.
     * A page that gets too big for the JVM's 64 KB method limit with the calls in it is left as Lucee compiled it.
     */
    /**
     * The methods (name and descriptor) with a conditional jump on one of the lines: a function whose lines have no
     * expression with a branch needs no probe, and one that has is probed whole, because the analysis counts the jumps of a
     * statement and compares them with what the source says.
     */
    private static java.util.Set<String> functionsWith(ClassReader reader, java.util.BitSet lines) {
        java.util.Set<String> found = new java.util.HashSet<>();
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String method, String desc, String sig, String[] ex) {
                if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                    return null;
                }
                String key = method + desc;
                return new MethodVisitor(Opcodes.ASM9) {
                    private int line = -1;

                    @Override
                    public void visitLineNumber(int l, org.objectweb.asm.Label start) {
                        line = l;
                    }

                    @Override
                    public void visitJumpInsn(int op, org.objectweb.asm.Label label) {
                        if (line >= 0 && lines.get(line) && ((op >= Opcodes.IFEQ && op <= Opcodes.IF_ACMPNE) || op == Opcodes.IFNULL || op == Opcodes.IFNONNULL)) {
                            found.add(key);
                        }
                    }
                };
            }
        }, ClassReader.SKIP_FRAMES);
        return found;
    }

    private static byte[] probe(ClassLoader loader, String name, byte[] bytes) {
        try {
            ClassReader reader = new ClassReader(bytes);
            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            String dotted = name.replace('/', '.');
            java.util.BitSet lines = Probes.takeCandidates(dotted);
            java.util.Set<String> wanted = lines == null ? null : functionsWith(reader, lines);
            if (wanted != null && wanted.isEmpty()) {
                Probes.discard(loader, dotted); // what an earlier definition of the class had
                return null; // nothing in this page that can hold a branch of an expression
            }
            Probes.begin(loader, dotted);
            java.util.Set<String> elvis = ElvisHandlers.find(reader);
            int[] jumps = {0};
            reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
                @Override
                public MethodVisitor visitMethod(int access, String method, String desc, String sig, String[] ex) {
                    MethodVisitor mv = super.visitMethod(access, method, desc, sig, ex);
                    if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0 || wanted != null && !wanted.contains(method + desc)) {
                        return mv;
                    }
                    boolean elvisMethod = elvis.contains(method + desc);
                    return new MethodVisitor(Opcodes.ASM9, mv) {
                        private int line = -1;
                        // in a method of a ?: (see ElvisHandlers): the handlers, then where the right side starts and the id of its test
                        private final java.util.Set<org.objectweb.asm.Label> handlers = new java.util.HashSet<>();
                        private org.objectweb.asm.Label right;
                        private int rightId;
                        private boolean atRight;

                        @Override
                        public void visitTryCatchBlock(org.objectweb.asm.Label start, org.objectweb.asm.Label end, org.objectweb.asm.Label handler, String type) {
                            if (elvisMethod && ElvisHandlers.CAUGHT.equals(type)) {
                                handlers.add(handler);
                            }
                            super.visitTryCatchBlock(start, end, handler, type);
                        }

                        @Override
                        public void visitLabel(org.objectweb.asm.Label label) {
                            atRight |= label == right;
                            super.visitLabel(label);
                        }

                        // after the label and its frame: the first instruction of the handler is a POP
                        @Override
                        public void visitInsn(int opcode) {
                            if (atRight && opcode == Opcodes.POP) {
                                super.visitLdcInsn(rightId);
                                super.visitMethodInsn(Opcodes.INVOKESTATIC, PROBES, "elvisRight", "(I)V", false);
                                atRight = false;
                            }
                            super.visitInsn(opcode);
                        }

                        @Override
                        public void visitLineNumber(int l, org.objectweb.asm.Label start) {
                            line = l;
                            super.visitLineNumber(l, start);
                        }

                        @Override
                        public void visitJumpInsn(int op, org.objectweb.asm.Label label) {
                            String kind = op >= Opcodes.IFEQ && op <= Opcodes.IFLE ? "i1"
                                : op >= Opcodes.IF_ICMPEQ && op <= Opcodes.IF_ICMPLE ? "i2"
                                : op == Opcodes.IFNULL || op == Opcodes.IFNONNULL ? "r1"
                                : op == Opcodes.IF_ACMPEQ || op == Opcodes.IF_ACMPNE ? "r2" : null;
                            if (op == Opcodes.IFNULL && handlers.contains(label)) {
                                rightId = Probes.add(loader, dotted, method, line, op);
                                right = label;
                                jumps[0]++;
                                super.visitInsn(Opcodes.DUP);
                                super.visitLdcInsn(rightId);
                                super.visitMethodInsn(Opcodes.INVOKESTATIC, PROBES, "elvisLeft", "(Ljava/lang/Object;I)V", false);
                            } else if (kind != null) {
                                int id = Probes.add(loader, dotted, method, line, op);
                                jumps[0]++;
                                boolean two = kind.equals("i2") || kind.equals("r2");
                                super.visitInsn(two ? Opcodes.DUP2 : Opcodes.DUP);
                                super.visitLdcInsn(id);
                                super.visitLdcInsn(op);
                                String d = kind.equals("i1") ? "(III)V" : kind.equals("i2") ? "(IIII)V"
                                    : kind.equals("r1") ? "(Ljava/lang/Object;II)V" : "(Ljava/lang/Object;Ljava/lang/Object;II)V";
                                super.visitMethodInsn(Opcodes.INVOKESTATIC, PROBES, kind, d, false);
                            }
                            super.visitJumpInsn(op, label);
                        }
                    };
                }
            }, 0);
            if (jumps[0] == 0) {
                Probes.discard(loader, dotted);
                return null;
            }
            return writer.toByteArray();
        } catch (Throwable t) {
            Probes.failed(loader, name.replace('/', '.'));
            System.err.println("lucee-coverage agent: cannot instrument " + name + " (the branches inside its expressions are listed as not-probed): " + t);
            return null;
        }
    }
}
