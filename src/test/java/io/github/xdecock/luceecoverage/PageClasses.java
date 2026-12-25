package io.github.xdecock.luceecoverage;

import java.io.ByteArrayInputStream;
import java.io.InputStream;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Compiled pages for the tests: a class whose method calls {@code exeLogStart(offset, id)} before every statement, the way
 * Lucee compiles a page while the execution log is on. The class is defined by a loader that can also give back its bytes,
 * which is what {@link ExecutableLines} reads.
 */
final class PageClasses {

    private PageClasses() {
    }

    static final class Loader extends ClassLoader {
        private final String name;
        private final byte[] bytes;

        Loader(String name, byte[] bytes) {
            super(PageClasses.class.getClassLoader());
            this.name = name;
            this.bytes = bytes;
        }

        Class<?> define() {
            return defineClass(name, bytes, 0, bytes.length);
        }

        @Override
        public InputStream getResourceAsStream(String resource) {
            return resource.equals(name.replace('.', '/') + ".class") ? new ByteArrayInputStream(bytes) : super.getResourceAsStream(resource);
        }
    }

    /** A page that logs these offsets, each pushed with the instruction a compiler would choose for its size. */
    static Class<?> page(String name, int... offsets) {
        return new Loader(name, bytes(name, offsets)).define();
    }

    static byte[] bytes(String name, int... offsets) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, name.replace('.', '/'), null, "java/lang/Object", null);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "run", "(Llucee/runtime/PageContext;)V", null, null);
        mv.visitCode();
        int id = 0;
        for (int offset : offsets) {
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            push(mv, offset);
            mv.visitLdcInsn("id" + id++);
            mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "lucee/runtime/PageContext", "exeLogStart", "(ILjava/lang/String;)V", false);
        }
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    /**
     * A page whose statements are given as {@code offset, text} pairs: a text is a statement that writes a literal, the way Lucee compiles
     * the text between two tags (exeLogStart, then {@code PageContext.write("...")}); a null text is a statement of another kind, a String[] a text compiled in concatenated pieces.
     */
    static Class<?> pageWithTexts(String name, Object... offsetsAndTexts) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, name.replace('.', '/'), null, "java/lang/Object", null);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "run", "(Llucee/runtime/PageContext;)V", null, null);
        mv.visitCode();
        for (int i = 0; i < offsetsAndTexts.length; i += 2) {
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            push(mv, (Integer) offsetsAndTexts[i]);
            mv.visitLdcInsn("id" + i);
            mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "lucee/runtime/PageContext", "exeLogStart", "(ILjava/lang/String;)V", false);
            Object given = offsetsAndTexts[i + 1];
            if (given != null) {
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                if (given instanceof String[]) {
                    // a very long literal: Lucee compiles it in pieces, joined pair by pair with String.concat
                    String[] pieces = (String[]) given;
                    mv.visitLdcInsn(pieces[0]);
                    mv.visitLdcInsn(pieces[1]);
                    concat(mv);
                    for (int p = 2; p < pieces.length; p += 2) {
                        mv.visitLdcInsn(pieces[p]);
                        mv.visitLdcInsn(pieces[p + 1]);
                        concat(mv);
                        concat(mv);
                    }
                } else {
                    mv.visitLdcInsn(given);
                }
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "lucee/runtime/PageContext", "write", "(Ljava/lang/String;)V", false);
            }
        }
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        return new Loader(name, cw.toByteArray()).define();
    }

    private static void concat(MethodVisitor mv) {
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "concat", "(Ljava/lang/String;)Ljava/lang/String;", false);
    }

    static void push(MethodVisitor mv, int value) {
        if (value >= -1 && value <= 5) {
            mv.visitInsn(Opcodes.ICONST_0 + value);
        } else if (value >= Byte.MIN_VALUE && value <= Byte.MAX_VALUE) {
            mv.visitIntInsn(Opcodes.BIPUSH, value);
        } else if (value >= Short.MIN_VALUE && value <= Short.MAX_VALUE) {
            mv.visitIntInsn(Opcodes.SIPUSH, value);
        } else {
            mv.visitLdcInsn(value);
        }
    }
}
