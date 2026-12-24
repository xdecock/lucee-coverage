package io.github.xdecock.luceecoverage.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.Field;
import java.util.BitSet;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** A page class defined again under the same name and loader, and not probed this time, keeps nothing of its previous definition. */
class StaleProbesTest {

    /** The transformer of these tests turns the probes on for the whole JVM: the other tests expect them off. */
    @AfterAll
    static void probesOff() throws Exception {
        Field enabled = Probes.class.getDeclaredField("enabled");
        enabled.setAccessible(true);
        enabled.set(null, false);
    }

    private static final class Definer extends ClassLoader {
        Definer() {
            super(StaleProbesTest.class.getClassLoader());
        }

        Class<?> define(String name, byte[] bytes) {
            return defineClass(name.replace('/', '.'), bytes, 0, bytes.length);
        }
    }

    /** A page with one conditional jump, on line 3. */
    private static byte[] page(String name) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "call", "(I)I", null, null);
        mv.visitCode();
        Label start = new Label();
        mv.visitLabel(start);
        mv.visitLineNumber(3, start);
        Label zero = new Label();
        mv.visitVarInsn(Opcodes.ILOAD, 0);
        mv.visitJumpInsn(Opcodes.IFEQ, zero);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitInsn(Opcodes.IRETURN);
        mv.visitLabel(zero);
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitInsn(Opcodes.IRETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    /** The first definition of the page, probed. */
    private static Class<?> probed(Transformer transformer, Definer loader, String name) {
        byte[] changed = transformer.transform(loader, name, null, null, page(name));
        assertNotNull(changed);
        Class<?> defined = loader.define(name, changed);
        assertEquals(1, Probes.jumps(defined).size());
        return defined;
    }

    /** A definition of the page whose probes could not be written: bytes that are not a class. */
    private static Class<?> notProbed(Transformer transformer, Definer loader, String name) {
        PrintStream before = System.err;
        System.setErr(new PrintStream(new ByteArrayOutputStream()));
        try {
            assertNull(transformer.transform(loader, name, null, null, new byte[] {1, 2, 3}));
        } finally {
            System.setErr(before);
        }
        Class<?> defined = loader.define(name, page(name));
        assertTrue(Probes.notProbed(defined));
        return defined;
    }

    private static void leaveOut(String name) {
        Hook.filtered(name.replace('/', '.'), false);
    }

    /** The source was looked at and no line that may hold a branch has a jump. */
    private static void noCandidate(String name) {
        BitSet lines = new BitSet();
        lines.set(99);
        Probes.candidates(name.replace('/', '.'), lines);
    }

    @Test
    void aPageNowLeftOutKeepsNoJumps() {
        Transformer transformer = new Transformer(true);
        Definer loader = new Definer();
        String name = "stale/leftout_cfm$cf";
        Class<?> defined = probed(transformer, loader, name);
        leaveOut(name);

        assertNull(transformer.transform(loader, name, defined, null, page(name)));

        assertEquals(0, Probes.jumps(defined).size());
    }

    @Test
    void aPageNowLeftOutIsNoLongerNotProbed() {
        Transformer transformer = new Transformer(true);
        Definer loader = new Definer();
        String name = "stale/leftoutfailed_cfm$cf";
        Class<?> defined = notProbed(transformer, loader, name);
        leaveOut(name);

        assertNull(transformer.transform(loader, name, defined, null, page(name)));

        assertFalse(Probes.notProbed(defined));
    }

    @Test
    void aPageNowWithoutACandidateKeepsNoJumps() {
        Transformer transformer = new Transformer(true);
        Definer loader = new Definer();
        String name = "stale/nocandidate_cfm$cf";
        Class<?> defined = probed(transformer, loader, name);
        noCandidate(name);

        assertNull(transformer.transform(loader, name, defined, null, page(name)));

        assertEquals(0, Probes.jumps(defined).size());
    }

    @Test
    void aPageNowWithoutACandidateIsNoLongerNotProbed() {
        Transformer transformer = new Transformer(true);
        Definer loader = new Definer();
        String name = "stale/nocandidatefailed_cfm$cf";
        Class<?> defined = notProbed(transformer, loader, name);
        noCandidate(name);

        assertNull(transformer.transform(loader, name, defined, null, page(name)));

        assertFalse(Probes.notProbed(defined));
    }
}
