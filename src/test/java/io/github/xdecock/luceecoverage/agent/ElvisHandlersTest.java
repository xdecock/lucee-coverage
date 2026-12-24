package io.github.xdecock.luceecoverage.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import io.github.xdecock.luceecoverage.Recorder;
import lucee.runtime.PageContext;

/**
 * The method Lucee compiles for a {@code ?:} whose left side is not a variable, written with ASM as 6.0 to 8.0 write it, and the things
 * that are close to it and are not it. The argument of the generated method stands for the left side: a {@code PageContext} that is null
 * is a null left side, {@code toString()} of it is what throws.
 */
class ElvisHandlersTest {

    private static final String PC = "lucee/runtime/PageContext";
    private static final String DESC = "(L" + PC + ";)Ljava/lang/Object;";

    private static int names;

    @BeforeEach
    void start() {
        Recorder.active = true;
    }

    @AfterEach
    void stop() {
        Recorder.active = false;
    }

    /** What differs from the shape of Lucee. */
    private enum Shape { LUCEE, FRAMES_WRITER_DEAD_CODE, OTHER_NAME, PUBLIC, CATCHES_THROWABLE, RANGE_NOT_FROM_THE_START, HANDLER_NOT_THE_NULL_TARGET }

    /**
     * {@code Object m(PageContext pc) { try { Object v = pc.toString(); DUP; IFNULL H; ARETURN } ... H: POP; GOTO R; R: return "right"; }}
     * with {@code pc == null} standing for a left side that throws (a NullPointerException), and a pc whose toString() is null for a null one.
     */
    private static byte[] page(String name, String method, Shape shape) {
        // FRAMES_WRITER_DEAD_CODE: as 7.1 writes it, frames computed, the unreachable GOTO replaced by NOP ... ATHROW; else as 6.0 does, the GOTO kept
        boolean frames = shape == Shape.FRAMES_WRITER_DEAD_CODE;
        ClassWriter cw = new ClassWriter(frames ? ClassWriter.COMPUTE_FRAMES : ClassWriter.COMPUTE_MAXS);
        cw.visit(frames ? Opcodes.V11 : Opcodes.V1_5, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        int access = (shape == Shape.PUBLIC ? Opcodes.ACC_PUBLIC : Opcodes.ACC_PRIVATE) | Opcodes.ACC_FINAL;
        MethodVisitor mv = cw.visitMethod(access, method, DESC, null, null);
        Label from = new Label();
        Label to = new Label();
        Label handler = new Label();
        Label nothing = new Label();
        Label right = new Label();
        mv.visitCode();
        String type = shape == Shape.CATCHES_THROWABLE ? "java/lang/Throwable" : "java/lang/Exception";
        mv.visitTryCatchBlock(from, to, handler, type);
        if (shape == Shape.RANGE_NOT_FROM_THE_START) {
            mv.visitInsn(Opcodes.NOP);
        }
        mv.visitLabel(from);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Object", "toString", "()Ljava/lang/String;", false);
        mv.visitInsn(Opcodes.DUP);
        mv.visitJumpInsn(Opcodes.IFNULL, shape == Shape.HANDLER_NOT_THE_NULL_TARGET ? nothing : handler);
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitLabel(to);
        mv.visitJumpInsn(Opcodes.GOTO, right); // unreachable
        if (shape == Shape.HANDLER_NOT_THE_NULL_TARGET) {
            mv.visitLabel(nothing);
            mv.visitInsn(Opcodes.POP);
            mv.visitJumpInsn(Opcodes.GOTO, right);
        }
        mv.visitLabel(handler);
        mv.visitInsn(Opcodes.POP);
        mv.visitJumpInsn(Opcodes.GOTO, right);
        mv.visitLabel(right);
        mv.visitLdcInsn("right");
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        MethodVisitor init = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitCode();
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(0, 0);
        init.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static boolean found(Shape shape, String method) {
        return !ElvisHandlers.find(new ClassReader(page("Shape$cf", method, shape))).isEmpty();
    }

    @Test
    void theShapeOfLuceeIsFound() {
        assertEquals(true, found(Shape.LUCEE, "elImy1q03d5"));
        assertEquals(true, found(Shape.FRAMES_WRITER_DEAD_CODE, "elImy1q03d5"));
    }

    @Test
    void whatIsOnlyCloseToItIsNot() {
        assertEquals(false, found(Shape.LUCEE, "udfCall1"));
        for (Shape shape : new Shape[] {Shape.PUBLIC, Shape.CATCHES_THROWABLE, Shape.RANGE_NOT_FROM_THE_START, Shape.HANDLER_NOT_THE_NULL_TARGET}) {
            assertEquals(false, found(shape, "elImy1q03d5"), shape.name());
        }
    }

    /** A loader that sees the agent and stands for Lucee's page loader, with a stand-in PageContext. */
    private static final class Pages extends URLClassLoader {
        Pages() {
            super(new URL[0], ElvisHandlersTest.class.getClassLoader());
        }

        Class<?> define(String name, byte[] bytes) {
            return defineClass(name, bytes, 0, bytes.length);
        }
    }

    /** Transforms the page as the agent does and runs it with each left side; returns the class. */
    private static Class<?> run(String method, Shape shape, Object... values) throws Exception {
        String name = "elvis" + (++names) + "$cf";
        Pages loader = new Pages();
        byte[] original = page(name, method, shape);
        byte[] changed = new Transformer(true).transform(loader, name, null, null, original);
        Class<?> type = loader.define(name, changed);
        Object page = type.getDeclaredConstructor().newInstance();
        for (Object value : values) {
            method(type, method).invoke(page, value);
        }
        return type;
    }

    private static Method method(Class<?> type, String name) throws Exception {
        Method m = type.getDeclaredMethod(name, PageContext.class);
        m.setAccessible(true);
        return m;
    }

    private static List<Long> arms(Class<?> type) {
        List<Map<String, Object>> jumps = Probes.jumps(type);
        assertEquals(1, jumps.size());
        assertEquals(Opcodes.IFNULL, jumps.get(0).get("opcode"));
        return List.of((Long) jumps.get(0).get("fall"), (Long) jumps.get(0).get("taken"));
    }

    /** A left side whose value is {@code value}. */
    private static PageContext value(String value) {
        return new PageContext(null) {
            @Override
            public String toString() {
                return value;
            }
        };
    }

    @Test
    void theRightArmCountsTheNullAndWhatIsThrownAndTheLeftArmTheRest() throws Exception {
        for (Shape shape : new Shape[] {Shape.LUCEE, Shape.FRAMES_WRITER_DEAD_CODE}) {
            // a null pc is a left side that throws (NullPointerException)
            Class<?> type = run("elA", shape, value("a"), value(null), null, null, value("b"), value("c"), null);

            assertEquals(List.of(3L, 4L), arms(type), shape.name());
        }
    }

    @Test
    void aLeftSideThatOnlyThrowsIsCounted() throws Exception {
        assertEquals(List.of(0L, 2L), arms(run("elA", Shape.LUCEE, null, null)));
    }

    @Test
    void thePageAnswersAsBefore() throws Exception {
        Class<?> type = run("elA", Shape.LUCEE);
        Method m = method(type, "elA");
        Object page = type.getDeclaredConstructor().newInstance();

        assertEquals("a", m.invoke(page, value("a")));
        assertEquals("right", m.invoke(page, value(null)));
        assertEquals("right", m.invoke(page, (Object) null));
    }

    /** Lucee catches Exception: an Error goes through, and no arm was taken. */
    @Test
    void anErrorOfTheLeftSideIsInNeitherArm() throws Exception {
        Class<?> type = run("elA", Shape.LUCEE);
        Method m = method(type, "elA");
        Object page = type.getDeclaredConstructor().newInstance();
        PageContext error = new PageContext(null) {
            @Override
            public String toString() {
                throw new StackOverflowError();
            }
        };

        assertThrows(InvocationTargetException.class, () -> m.invoke(page, error));

        assertEquals(List.of(0L, 0L), arms(type));
    }

    /** The same code in a method of the page (a try and catch of its own) is counted by its jump, as before. */
    @Test
    void aTryOfAnotherMethodIsNotCounted() throws Exception {
        Class<?> type = run("udfCall1", Shape.LUCEE, value("a"), value(null), null);

        assertEquals(List.of(1L, 1L), arms(type));
    }
}
