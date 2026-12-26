package io.github.xdecock.luceecoverage.agent;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

import io.github.xdecock.luceecoverage.analysis.EngineCharset;
import io.github.xdecock.luceecoverage.analysis.SourceText;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Makes the default of a function's argument a logged statement, when it is an expression.
 * <p>
 * Lucee compiles the defaults of a page's functions into the page method {@code udfDefaultValue(PageContext, int function, int argument,
 * Object)} (and {@code udfDefaultValue1}, {@code 2}, ... when the page has more than ten functions): one arm for each argument that has a
 * default, {@code if (argument == n) return <default>;}. Lucee only writes its {@code exeLogStart} calls in the methods whose name has "call"
 * in it, so the arms are never logged, and a default that is evaluated leaves no trace.
 * <p>
 * By default only the defaults that are <em>expressions</em> ({@code now()}, {@code #1 + 1#}, {@code []}, {@code arguments.x}) are probed; {@code defaults=all}
 * probes the literal ones ({@code "x"}, {@code 1}, {@code true}, {@code null}) too. Lucee evaluates a default for more than a call: the metadata of a
 * function ({@code getMetaData}) evaluates the literal ones, a dump ({@code UDFUtil}, through {@code UDFImpl.getDefaultValue}) evaluates every one. Neither is an
 * execution, so a probe does not log whatever evaluates its arm: it logs when the call is a real one, one that needs the default of a missing (or
 * null) argument. The real calls of {@code UDFImpl} are told apart by {@link DefaultGate}, which patches it to pass a marker the probe waits for.
 * The probe is the call the compiler would have written, {@code pc.exeLogStart(offset, id)}, so it takes the way of any statement;
 * the offset is the last non-blank character of the line the arm is compiled from, written in the source of the page ({@link #prepare}).
 * <p>
 * Fail closed: the arms are found by their shape (the guard {@code if (argument == n)}, then a body that ends with the return) and nothing is
 * written for a method, an arm or a page that is not as expected. The inserted code is straight (no jump, a balanced stack), so the frames of the
 * class stay valid. What was written is kept for {@link #offsetsOf(Class)}: the executable lines of the page are the offsets of its probes.
 */
public final class DefaultProbe {

    private DefaultProbe() {
    }

    private static final String PAGE_CONTEXT = "lucee/runtime/PageContext";
    private static final String DEFAULT_DESC = "(L" + PAGE_CONTEXT + ";IILjava/lang/Object;)Ljava/lang/Object;";
    private static final String METHOD_PREFIX = "udfDefaultValue";
    /** the local variable of the PageContext, of the argument index and of the Object that is returned when there is no default (instance method) */
    private static final int PC = 1;
    private static final int ARGUMENT = 3;
    private static final int PASS_THROUGH = 4;

    private static final String ARGS = System.getProperty("io.github.xdecock.luceecoverage.agent.args");
    private static volatile boolean enabled = !option("defaults=off");
    /** {@code defaults=all}: the literal defaults are probed as well (gated on a real call, see {@link DefaultGate}). Not the default: a literal default evaluated by nobody is rarely a statement worth a line. */
    private static volatile boolean literals = option("defaults=all");

    /** The values of {@code defaults=}: {@code expressions} (what is not said), {@code all}, {@code off}. */
    static boolean isMode(String value) {
        return value.equalsIgnoreCase("expressions") || value.equalsIgnoreCase("all") || value.equalsIgnoreCase("off");
    }

    private static boolean option(String wanted) {
        if (ARGS != null) {
            for (String option : ARGS.split(",")) {
                if (option.replace(" ", "").equalsIgnoreCase(wanted)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * What is known of the patch of UDFImpl (see {@link DefaultGate}): 0 not yet seen, 1 patched, -1 UDFImpl was not as expected and is left alone.
     * Without the patch no real call ever passes the marker the probes wait for, so nothing is written: the lines of the defaults are listed as not logged instead.
     */
    private static volatile int gate;

    static void gate(boolean patched) {
        gate = patched ? 1 : -1;
    }

    /** For the tests: 0 not yet seen, 1 patched, -1 left alone. */
    static int gateState() {
        return gate;
    }

    /** For the tests. */
    static void resetGate() {
        gate = 0;
        forgetWritten();
    }

    /** Whether the agent probes the defaults of the arguments ({@code defaults=off} in its arguments says no). */
    public static boolean enabled() {
        return enabled;
    }

    /** For the tests. */
    static void enabled(boolean on) {
        enabled = on;
    }

    /** For the tests. */
    static void literals(boolean on) {
        literals = on;
    }

    // ---- the offsets: what is known of a page between its compilation and its class ------------------------------------------------

    /** What is known of a page when it is compiled: where its source is, and how the engine shifts the offsets of a script component. */
    private static final class Source {
        final byte[] bytes;
        final String path;
        final int shift;
        final long length;
        final long modified;

        Source(byte[] bytes, String path, int shift) {
            this.bytes = bytes;
            this.path = path;
            this.shift = shift;
            java.io.File file = new java.io.File(path);
            this.length = bytes != null ? bytes.length : file.length();
            this.modified = file.lastModified();
        }

        byte[] read() throws java.io.IOException {
            return bytes != null ? bytes : java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path));
        }
    }

    /**
     * class name -> path -> source, from the compilation of the page until its class is defined. A name is relative to its mapping, so pages of several
     * sources can share one, and the loader Hook is given is the engine's, not the one that will define the class: which of the pending sources a class
     * was compiled from is told by the length and the date of the source that the class states (see {@link #take}).
     */
    private static final Map<String, Map<String, Source>> LINES = new ConcurrentHashMap<>();
    private static final int MAX_PENDING = 20000;

    /** A page class with its probes, and the offsets they log. */
    static final class Written {
        final byte[] bytes;
        final int[] offsets;

        Written(byte[] bytes, int[] offsets) {
            this.bytes = bytes;
            this.offsets = offsets;
        }
    }

    /** class name and digest of the bytes Lucee compiled -> what was written for them, for the next time the engine defines those bytes. */
    private static final Map<String, Written> WRITTEN_AGAIN = new ConcurrentHashMap<>();

    /** The most bytes of rewritten classes WRITTEN_AGAIN keeps (each entry holds a whole class): over it, it is cleared like it is over MAX_PENDING entries. */
    static final long MAX_WRITTEN_BYTES = 64L * 1024 * 1024;
    private static long writtenBytes;

    /** Keeps what was written for the bytes of {@code key}; the whole memory is dropped when it is over the entries or the bytes it may hold. */
    static synchronized void remember(String key, Written written) {
        long size = written.bytes.length;
        if (WRITTEN_AGAIN.size() >= MAX_PENDING || writtenBytes + size > MAX_WRITTEN_BYTES) {
            forgetWritten();
        }
        WRITTEN_AGAIN.put(key, written);
        writtenBytes += size;
    }

    static synchronized void forgetWritten() {
        WRITTEN_AGAIN.clear();
        writtenBytes = 0;
    }

    /** For the tests. */
    static int writtenAgainSize() {
        return WRITTEN_AGAIN.size();
    }

    private static String identity(String dotted, byte[] bytes) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
            return dotted + ":" + java.util.Base64.getEncoder().encodeToString(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
    private static final java.util.regex.Pattern RENAMED = java.util.regex.Pattern.compile("^(.+\\$cf)\\$[0-9a-z]+$");

    /**
     * Keeps, for the page class about to be defined, where its source is: the class has the lines of its arms and nothing else, and a probe logs the
     * last non-blank character of the line of its arm. Called when the page is compiled (see {@link Hook#accept}); the file is read only when the
     * class has an arm to probe, which most pages have not.
     *
     * @param path  the page's source file
     * @param bytes its content when the caller has it, else null (it is read from {@code path})
     * @param shift how many characters too far the engine counts the offsets of a script component (see {@code PageFiles.scriptShift})
     */
    static void prepare(String className, String path, byte[] bytes, int shift) {
        if (LINES.size() >= MAX_PENDING) {
            LINES.clear(); // classes that were never defined (loaded from a cache): they are not probed
        }
        Source source = new Source(bytes, path, shift);
        LINES.compute(className, (name, byPath) -> {
            Map<String, Source> pending = byPath == null ? new HashMap<>() : byPath;
            pending.put(path, source);
            return pending;
        });
    }

    /**
     * Offset of the last character of each line that is not white space (the line start when the line is blank); index 0 is unused. The last one
     * and not the first: a statement starts at the first (a {@code var f = function( a = now() ) {} } is both), and a default must not add its
     * hits to the count of that statement.
     */
    static int[] lineOffsets(byte[] bytes, Charset charset, int shift) {
        String text = SourceText.raw(bytes, charset);
        int start = text.startsWith("\uFEFF") ? 1 : 0; // the offsets of the engine do not count a byte order mark
        int[] out = new int[16];
        int n = 1;
        int i = start;
        int length = text.length();
        while (i <= length) {
            int end = i;
            while (end < length && !SourceText.isLineEnd(text, end)) {
                end++;
            }
            int last = end - 1;
            while (last >= i && (text.charAt(last) == ' ' || text.charAt(last) == '\t' || text.charAt(last) == '\r')) {
                last--;
            }
            if (n == out.length) {
                out = Arrays.copyOf(out, n * 2);
            }
            out[n++] = (last < i ? i : last) - start + shift;
            i = end + 1;
        }
        return Arrays.copyOf(out, n);
    }

    private static volatile String engineVersion;

    /**
     * How many characters too far the engine counts the offsets of a script component (10 on Lucee 5.3 to 6.1, which count them from an internal
     * wrapper, else 0; what {@code PageFiles.scriptShift} says), or -1 when the engine's version cannot be read: a page is not probed then.
     */
    static int scriptShift(ClassLoader loader) {
        String version = engineVersion;
        if (version == null) {
            version = readVersion(loader);
            if (version == null) {
                version = readVersion(Thread.currentThread().getContextClassLoader());
            }
            if (version == null) {
                return -1;
            }
            engineVersion = version;
        }
        try {
            String[] parts = version.split("\\.");
            int major = Integer.parseInt(parts[0]);
            int minor = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
            return major < 6 || major == 6 && minor < 2 ? 10 : 0;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String readVersion(ClassLoader loader) {
        if (loader == null) {
            return null;
        }
        try {
            Object engine = Class.forName("lucee.loader.engine.CFMLEngineFactory", true, loader).getMethod("getInstance").invoke(null);
            Object info = engine.getClass().getMethod("getInfo").invoke(engine);
            return String.valueOf(info.getClass().getMethod("getVersion").invoke(info));
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            return null;
        }
    }

    // ---- the probes written, by page class ---------------------------------------------------------------------------------------------

    /** The offsets of the probes of the classes one class loader defined; a loader that is collected takes them with it. */
    private static final Map<ClassLoader, Map<String, int[]>> WRITTEN = Collections.synchronizedMap(new WeakHashMap<>());
    /** The lines of the arms that could not be probed, the same way. */
    private static final Map<ClassLoader, Map<String, int[]>> MISSED = Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * The offsets the page class's default probes log, in the numbering of the engine (script shift included): empty for a class that has none, one that
     * was compiled before the agent or that this agent left as Lucee wrote it. The analysis counts them as statements, 0 when they never ran.
     */
    public static int[] offsetsOf(Class<?> pageClass) {
        if (gate < 0) {
            return new int[0];
        }
        ClassLoader loader = pageClass.getClassLoader();
        Map<String, int[]> byClass = loader == null ? null : WRITTEN.get(loader);
        int[] found = byClass == null ? null : byClass.get(pageClass.getName());
        return found == null ? new int[0] : found;
    }

    // ---- finding the arms ------------------------------------------------------------------------------------------------------

    /** What a method does, as a list: an instruction, a jump, a label or a line number. */
    private static final class Item {
        final int kind; // 0 instruction, 1 jump, 2 label, 3 line
        final int opcode;
        final int operand; // an int constant, a variable, or a line
        final String owner;
        final String name;
        final Label label;
        /** index of the instruction among the instructions of the method (the number the second pass counts to) */
        final int ordinal;

        Item(int kind, int opcode, int operand, String owner, String name, Label label, int ordinal) {
            this.kind = kind;
            this.opcode = opcode;
            this.operand = operand;
            this.owner = owner;
            this.name = name;
            this.label = label;
            this.ordinal = ordinal;
        }
    }

    /** An arm of a method that is to get a probe. */
    static final class Arm {
        final String method;
        final int ordinal;
        final int line;

        Arm(String method, int ordinal, int line) {
            this.method = method;
            this.ordinal = ordinal;
            this.line = line;
        }
    }

    /** Records the instructions of a method, in order; a visitor that ends up with the same count as the writer's (frames are not counted). */
    private static final class Listing extends MethodVisitor {
        final List<Item> items = new ArrayList<>();
        private int ordinal;

        Listing() {
            super(Opcodes.ASM9);
        }

        private void insn(int opcode, int operand, String owner, String name) {
            items.add(new Item(0, opcode, operand, owner, name, null, ordinal++));
        }

        @Override public void visitInsn(int op) { insn(op, 0, null, null); }
        @Override public void visitIntInsn(int op, int operand) { insn(op, operand, null, null); }
        @Override public void visitVarInsn(int op, int var) { insn(op, var, null, null); }
        @Override public void visitTypeInsn(int op, String type) { insn(op, 0, type, null); }
        @Override public void visitFieldInsn(int op, String owner, String name, String d) { insn(op, 0, owner, name); }
        @Override public void visitMethodInsn(int op, String owner, String name, String d, boolean itf) { insn(op, 0, owner, name); }
        @Override public void visitInvokeDynamicInsn(String name, String d, org.objectweb.asm.Handle h, Object... a) { insn(Opcodes.INVOKEDYNAMIC, 0, null, name); }
        @Override public void visitIincInsn(int var, int inc) { insn(Opcodes.IINC, var, null, null); }
        @Override public void visitLdcInsn(Object value) { insn(Opcodes.LDC, value instanceof Integer ? (Integer) value : Integer.MIN_VALUE, null, value instanceof String ? (String) value : null); }
        @Override public void visitMultiANewArrayInsn(String d, int n) { insn(Opcodes.MULTIANEWARRAY, n, d, null); }
        @Override public void visitTableSwitchInsn(int a, int b, Label d, Label... l) { insn(Opcodes.TABLESWITCH, 0, null, null); }
        @Override public void visitLookupSwitchInsn(Label d, int[] k, Label[] l) { insn(Opcodes.LOOKUPSWITCH, 0, null, null); }

        @Override
        public void visitJumpInsn(int op, Label label) {
            items.add(new Item(1, op, 0, null, null, label, ordinal++));
        }

        @Override
        public void visitLabel(Label label) {
            items.add(new Item(2, 0, 0, null, null, label, ordinal));
        }

        @Override
        public void visitLineNumber(int line, Label start) {
            items.add(new Item(3, 0, line, null, null, null, ordinal));
        }
    }

    /** Every arm of a default method that is an expression, in the order of the code; empty when the method is not as expected. */
    static List<Arm> arms(String method, List<Item> items) {
        List<Arm> found = new ArrayList<>();
        int n = items.size();
        // the line in force at each item, as the JVM reads the line number table: Lucee writes an entry only when the line changes, so the arms that
        // follow the first one on a line have none of their own, and the one they have inside the body (at the return) is the line after
        int[] inForce = new int[n];
        for (int i = 0, current = -1; i < n; i++) {
            if (items.get(i).kind == 3) {
                current = items.get(i).operand;
            }
            inForce[i] = current;
        }
        for (int i = 0; i < n; i++) {
            Item first = items.get(i);
            int after = first.kind == 0 && first.opcode == Opcodes.ILOAD ? endOfGuard(items, i) : -1; // each guard is found once, from its first instruction
            if (after < 0) {
                continue;
            }
            Label next = items.get(after).label; // the ifeq: where the code goes when the argument is another one
            // the body: from the instruction after the guard to the first return, up to the label the guard jumps to
            int firstInsn = -1;
            int lineAtFirst = -1;
            int lineWithin = -1;
            boolean literal = true;
            boolean jumps = false;
            boolean nullSupport = false;
            boolean ended = false;
            boolean none = false;
            int count = 0;
            int lastLine = -1;
            for (int j = after + 1; j < n; j++) {
                Item it = items.get(j);
                if (it.kind == 2 && it.label == next) {
                    break;
                }
                if (it.kind == 3) {
                    lastLine = it.operand;
                    if (lineWithin < 0) {
                        lineWithin = it.operand;
                    }
                    continue;
                }
                if (it.kind == 2 || ended) {
                    continue;
                }
                if (firstInsn < 0) {
                    firstInsn = it.ordinal;
                    lineAtFirst = inForce[j];
                }
                count++;
                if (it.kind == 0 && it.opcode == Opcodes.ARETURN) {
                    ended = true;
                    // no default: the value that was passed in is returned as it is
                    none = count == 2 && items.get(j - 1).kind == 0 && items.get(j - 1).opcode == Opcodes.ALOAD && items.get(j - 1).operand == PASS_THROUGH;
                    continue;
                }
                literal &= literalInsn(it);
                jumps |= it.kind == 1;
                nullSupport |= it.kind == 0 && it.opcode == Opcodes.INVOKESTATIC && "lucee/runtime/config/NullSupportHelper".equals(it.owner);
            }
            // a literal has no jump but the one of "null" (it asks whether null is a value or the key of the scope)
            literal &= !jumps || nullSupport;
            if (!ended || none || literal && !literals || firstInsn < 0) {
                continue;
            }
            int line = lineAtFirst >= 0 ? lineAtFirst : lineWithin;
            if (line > 0) {
                found.add(new Arm(method, firstInsn, line));
            }
        }
        return found;
    }

    /**
     * Whether the items from {@code i} are the guard of an arm, {@code if (argument == n)} as Lucee writes it: {@code iload 3, <constant>, if_icmpeq L1,
     * iconst_0, goto L2, L1, iconst_1, L2, ifeq next}; returns the index of the {@code ifeq}, or -1.
     */
    private static int endOfGuard(List<Item> items, int i) {
        int[] expect = {Opcodes.ILOAD, -1, Opcodes.IF_ICMPEQ, Opcodes.ICONST_0, Opcodes.GOTO, Opcodes.ICONST_1, Opcodes.IFEQ};
        int j = i;
        Label whenEqual = null;
        Label joined = null;
        for (int step = 0; step < expect.length; step++) {
            while (j < items.size() && (items.get(j).kind >= 2)) {
                Item skipped = items.get(j);
                if (skipped.kind == 2 && step == 5 && skipped.label != whenEqual) {
                    return -1;
                }
                j++;
            }
            if (j >= items.size()) {
                return -1;
            }
            Item it = items.get(j);
            boolean ok;
            if (step == 1) {
                ok = it.kind == 0 && (it.opcode >= Opcodes.ICONST_M1 && it.opcode <= Opcodes.ICONST_5 || it.opcode == Opcodes.BIPUSH || it.opcode == Opcodes.SIPUSH
                    || it.opcode == Opcodes.LDC && it.operand != Integer.MIN_VALUE);
            } else {
                ok = it.opcode == expect[step] && (it.kind == 1) == (expect[step] >= Opcodes.IFEQ && expect[step] <= Opcodes.GOTO);
                if (step == 0) {
                    ok &= it.operand == ARGUMENT;
                }
            }
            if (!ok) {
                return -1;
            }
            if (step == 2) {
                whenEqual = it.label;
            } else if (step == 4) {
                joined = it.label;
            }
            if (step == 6) {
                // the join label must sit between iconst_1 and ifeq
                boolean seenJoin = false;
                for (int k = j - 1; k >= 0 && items.get(k).kind != 0 && items.get(k).kind != 1; k--) {
                    seenJoin |= items.get(k).kind == 2 && items.get(k).label == joined;
                }
                return seenJoin ? j : -1;
            }
            j++;
        }
        return -1;
    }

    /** What a literal default is compiled to: constants, the helpers of {@code LiteralValue} (the constants of {@code ConstantsDouble} before Lucee 6), a boolean's field, {@code null}. Anything else is an expression. */
    private static boolean literalInsn(Item it) {
        switch (it.opcode) {
            case Opcodes.ICONST_M1: case Opcodes.ICONST_0: case Opcodes.ICONST_1: case Opcodes.ICONST_2: case Opcodes.ICONST_3: case Opcodes.ICONST_4:
            case Opcodes.ICONST_5: case Opcodes.LCONST_0: case Opcodes.LCONST_1: case Opcodes.DCONST_0: case Opcodes.DCONST_1: case Opcodes.FCONST_0:
            case Opcodes.FCONST_1: case Opcodes.FCONST_2: case Opcodes.BIPUSH: case Opcodes.SIPUSH: case Opcodes.LDC: case Opcodes.ACONST_NULL:
            case Opcodes.ARETURN:
                return true;
            case Opcodes.ALOAD:
                return it.operand == PC || it.operand == PASS_THROUGH;
            case Opcodes.INVOKESTATIC:
                return "lucee/runtime/type/LiteralValue".equals(it.owner) || "lucee/runtime/config/NullSupportHelper".equals(it.owner) && "full".equals(it.name)
                    || "lucee/runtime/op/Caster".equals(it.owner) && "toDouble".equals(it.name) // a number before Lucee 6: a constant, or a double boxed
                    || "java/lang/Boolean".equals(it.owner) || "java/lang/Double".equals(it.owner) || "java/lang/Integer".equals(it.owner) || "java/lang/Long".equals(it.owner);
            case Opcodes.GETSTATIC:
                return "java/lang/Boolean".equals(it.owner) || "lucee/commons/color/ConstantsDouble".equals(it.owner)
                    || "lucee/runtime/type/util/KeyConstants".equals(it.owner) && "_NULL".equals(it.name);
            case Opcodes.INVOKEVIRTUAL:
                // null with the full null support off asks the undefined scope for the key "null" (Lucee's literal null)
                return "lucee/runtime/PageContext".equals(it.owner) && "us".equals(it.name);
            case Opcodes.INVOKEINTERFACE:
                return "lucee/runtime/type/scope/Undefined".equals(it.owner) && "get".equals(it.name);
            case Opcodes.IFNE: case Opcodes.GOTO: case Opcodes.IFEQ:
                return it.kind == 1;
            default:
                return false;
        }
    }

    // ---- the rewrite ------------------------------------------------------------------------------------------------------------------

    /**
     * Writes the probes into the class of a page that was compiled with its lines known (see {@link #prepare}).
     *
     * @return the class with the probes, or null when there is nothing to write (no page source known, no arm that is an expression, a page
     *         that is not as expected) or when the class could not be rewritten: it then stays as Lucee compiled it
     */
    static byte[] rewrite(ClassLoader loader, String internalName, byte[] bytes) {
        String dotted = internalName.replace('/', '.');
        forget(loader, internalName); // a class defined again has the probes of its own compilation, or none
        if (gate < 0) {
            // UDFImpl could not be patched: no real call would ever hit a probe, and a 0 would be a lie. The class is left as it is and the
            // lines of its defaults are listed as not logged.
            LINES.remove(dotted);
            try {
                Map<String, List<Arm>> arms = armsOf(new ClassReader(bytes));
                if (!arms.isEmpty()) {
                    missed(loader, dotted, arms);
                }
            } catch (Throwable t) {
                missed(loader, dotted, new int[] {1}); // not even readable: what it lacks is not known
            }
            return null;
        }
        Map<String, List<Arm>> byMethod;
        ClassReader reader;
        try {
            reader = new ClassReader(bytes);
            byMethod = armsOf(reader);
        } catch (Throwable t) {
            missed(loader, dotted, new int[] {1}); // not even readable: what it lacks is not known
            System.err.println("lucee-coverage agent: cannot probe the defaults of " + internalName + ": " + t);
            return null;
        }
        long[] stamp = stampOf(reader);
        Source known = take(dotted, stamp);
        if (known == null) {
            // Lucee 7 defines a page compiled again, while the old class is loaded, under a numbered name (a_cfc$cf becomes a_cfc$cf$1)
            java.util.regex.Matcher renamed = RENAMED.matcher(dotted);
            if (renamed.matches()) {
                known = take(renamed.group(1), stamp);
            }
        }
        if (byMethod.isEmpty()) {
            return null;
        }
        if (known == null) {
            // Not compiled now: the engine may define the same compiled class again (Lucee 6 reads a page's class from its class file in a new
            // class loader, once per loader it makes), and the compilation that told where the source is happens once. The same bytes get the
            // same probes, or the classes of one page would not list the same statements.
            Written again = WRITTEN_AGAIN.get(identity(dotted, bytes));
            if (again == null) {
                missed(loader, dotted, byMethod); // compiled without this agent being told (the engine's class cache, say)
                return null;
            }
            WRITTEN.computeIfAbsent(loader, l -> new ConcurrentHashMap<>()).put(dotted, again.offsets);
            return again.bytes;
        }
        try {
            // the offsets: an arm whose line the source does not have is not probed, and no other is either (the page does not match its source)
            if (known.bytes == null && !java.nio.file.Files.isRegularFile(java.nio.file.Paths.get(known.path))) {
                missed(loader, dotted, byMethod);
                return null; // a page that is not a file (an archive, a memory resource): no source to read the lines from
            }
            byte[] bytesOfSource = known.read();
            if (stamp != null && bytesOfSource.length != stamp[0]) {
                missed(loader, dotted, byMethod);
                return null; // changed since it was compiled
            }
            // the offsets count characters of the charset the engine reads the file with: a guess would put the hits on another line
            EngineCharset.Reading read = EngineCharset.from(loader, known.path, bytesOfSource);
            if (read.assumed) {
                missed(loader, dotted, byMethod);
                return null;
            }
            boolean script = io.github.xdecock.luceecoverage.Coverage.isScriptComponent(known.path.replace('\\', '/'), SourceText.decode(bytesOfSource, read.charset));
            int[] lines = lineOffsets(bytesOfSource, read.charset, script ? known.shift : 0);
            List<Integer> offsets = new ArrayList<>();
            Map<String, Map<Integer, Object[]>> plan = new HashMap<>();
            int serial = 0;
            for (Map.Entry<String, List<Arm>> e : byMethod.entrySet()) {
                Map<Integer, Object[]> at = new HashMap<>();
                for (Arm arm : e.getValue()) {
                    if (arm.line >= lines.length) {
                        missed(loader, dotted, byMethod);
                        return null;
                    }
                    at.put(arm.ordinal, new Object[] {lines[arm.line], "lucee-coverage-default:" + dotted + ":" + e.getKey() + ":" + arm.ordinal});
                    offsets.add(lines[arm.line]);
                    serial++;
                }
                plan.put(e.getKey(), at);
            }
            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            int[] written = {0};
            reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                    MethodVisitor mv = super.visitMethod(access, name, desc, sig, ex);
                    Map<Integer, Object[]> at = desc.equals(DEFAULT_DESC) ? plan.get(name) : null;
                    if (at == null) {
                        return mv;
                    }
                    return new MethodVisitor(Opcodes.ASM9, mv) {
                        private int ordinal;
                        /** the labels since the last instruction */
                        private final List<Label> here = new ArrayList<>();
                        /** A frame names an object not yet built by the label of its NEW: with a probe before a NEW, the label that is at it now. */
                        private final Map<Label, Label> moved = new HashMap<>();

                        private void before() {
                            before(-1);
                        }

                        private void before(int typeOpcode) {
                            Object[] probe = at.get(ordinal++);
                            if (probe != null) {
                                // this.ud$hit(pc, defaultArgument, offset, id): logs when the call is a real one (see DefaultGate)
                                super.visitVarInsn(Opcodes.ALOAD, 0);
                                super.visitVarInsn(Opcodes.ALOAD, PC);
                                super.visitVarInsn(Opcodes.ALOAD, PASS_THROUGH);
                                super.visitLdcInsn(probe[0]);
                                super.visitLdcInsn(probe[1]);
                                super.visitMethodInsn(Opcodes.INVOKESPECIAL, internalName, HIT, HIT_DESC, false);
                                written[0]++;
                                if (typeOpcode == Opcodes.NEW) {
                                    Label atNew = new Label();
                                    super.visitLabel(atNew);
                                    for (Label label : here) {
                                        moved.put(label, atNew);
                                    }
                                }
                            }
                            here.clear();
                        }

                        private Object[] move(Object[] types) {
                            if (types == null || moved.isEmpty()) {
                                return types;
                            }
                            Object[] out = types.clone();
                            for (int i = 0; i < out.length; i++) {
                                Label to = out[i] instanceof Label ? moved.get(out[i]) : null;
                                if (to != null) {
                                    out[i] = to;
                                }
                            }
                            return out;
                        }

                        @Override
                        public void visitLabel(Label label) {
                            here.add(label);
                            super.visitLabel(label);
                        }

                        @Override
                        public void visitFrame(int type, int nLocal, Object[] local, int nStack, Object[] stack) {
                            super.visitFrame(type, nLocal, move(local), nStack, move(stack));
                        }

                        @Override public void visitInsn(int op) { before(); super.visitInsn(op); }
                        @Override public void visitIntInsn(int op, int operand) { before(); super.visitIntInsn(op, operand); }
                        @Override public void visitVarInsn(int op, int var) { before(); super.visitVarInsn(op, var); }
                        @Override public void visitTypeInsn(int op, String type) { before(op); super.visitTypeInsn(op, type); }
                        @Override public void visitFieldInsn(int op, String o, String n, String d) { before(); super.visitFieldInsn(op, o, n, d); }
                        @Override public void visitMethodInsn(int op, String o, String n, String d, boolean itf) { before(); super.visitMethodInsn(op, o, n, d, itf); }
                        @Override public void visitInvokeDynamicInsn(String n, String d, org.objectweb.asm.Handle h, Object... a) { before(); super.visitInvokeDynamicInsn(n, d, h, a); }
                        @Override public void visitJumpInsn(int op, Label l) { before(); super.visitJumpInsn(op, l); }
                        @Override public void visitLdcInsn(Object v) { before(); super.visitLdcInsn(v); }
                        @Override public void visitIincInsn(int v, int i) { before(); super.visitIincInsn(v, i); }
                        @Override public void visitTableSwitchInsn(int a, int b, Label d, Label... l) { before(); super.visitTableSwitchInsn(a, b, d, l); }
                        @Override public void visitLookupSwitchInsn(Label d, int[] k, Label[] l) { before(); super.visitLookupSwitchInsn(d, k, l); }
                        @Override public void visitMultiANewArrayInsn(String d, int n) { before(); super.visitMultiANewArrayInsn(d, n); }
                    };
                }

                @Override
                public void visitEnd() {
                    if (written[0] > 0) {
                        addHit(this, internalName);
                    }
                    super.visitEnd();
                }
            }, 0);
            if (written[0] != serial) {
                missed(loader, dotted, byMethod);
                return null; // the two passes did not see the same code: nothing is written
            }
            int[] sorted = offsets.stream().mapToInt(Integer::intValue).distinct().sorted().toArray();
            // first the class: a method that got too large for the JVM throws here, and then no probe is installed and no offset may be listed
            byte[] probed = writer.toByteArray();
            WRITTEN.computeIfAbsent(loader, l -> new ConcurrentHashMap<>()).put(dotted, sorted);
            remember(identity(dotted, bytes), new Written(probed, sorted));
            return probed;
        } catch (Throwable t) {
            missed(loader, dotted, byMethod);
            System.err.println("lucee-coverage agent: cannot probe the defaults of " + internalName + " (their lines are listed as not-probed): " + t);
            return null;
        }
    }

    /** The length and the date of the source a page class states it was compiled from ({@code getSourceLength}, {@code getSourceLastModified}), or null. */
    private static long[] stampOf(ClassReader reader) {
        Long[] found = new Long[2];
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                int at = name.equals("getSourceLength") ? 0 : name.equals("getSourceLastModified") ? 1 : -1;
                if (at < 0 || !desc.equals("()J")) {
                    return null;
                }
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitLdcInsn(Object value) {
                        found[at] = value instanceof Long ? (Long) value : null;
                    }

                    @Override
                    public void visitInsn(int opcode) {
                        if (opcode == Opcodes.LCONST_0 || opcode == Opcodes.LCONST_1) {
                            found[at] = (long) (opcode - Opcodes.LCONST_0);
                        }
                    }
                };
            }
        }, ClassReader.SKIP_FRAMES | ClassReader.SKIP_DEBUG);
        return found[0] == null || found[1] == null ? null : new long[] {found[0], found[1]};
    }

    /**
     * Takes the pending source a class of this name was compiled from: the one of the length and date the class states, or the only one when it
     * states none. Null when there is none, or when several could be it and their lines differ: a probe at another file's offset would count its lines.
     */
    private static Source take(String name, long[] stamp) {
        Source[] taken = {null};
        LINES.computeIfPresent(name, (n, pending) -> {
            List<Source> matching = new ArrayList<>();
            for (Source source : pending.values()) {
                if (stamp == null || source.length == stamp[0] && source.modified == stamp[1]) {
                    matching.add(source);
                }
            }
            if (matching.size() == 1 || stamp != null && !matching.isEmpty() && sameText(matching)) {
                taken[0] = matching.get(0);
                pending.remove(taken[0].path);
            } else if (stamp == null) {
                pending.clear(); // nothing will ever tell them apart
            }
            return pending.isEmpty() ? null : pending;
        });
        return taken[0];
    }

    /** Whether the sources give the same offsets: copies of one file under several mappings. */
    private static boolean sameText(List<Source> sources) {
        try {
            byte[] first = sources.get(0).read();
            for (Source source : sources) {
                if (source.shift != sources.get(0).shift || !Arrays.equals(first, source.read())) {
                    return false;
                }
            }
            return true;
        } catch (java.io.IOException e) {
            return false;
        }
    }

    /** The arms of the defaults that are expressions, by method: what is to be probed. */
    private static Map<String, List<Arm>> armsOf(ClassReader reader) {
        Map<String, List<Arm>> byMethod = new HashMap<>();
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                if (!name.startsWith(METHOD_PREFIX) || !desc.equals(DEFAULT_DESC) || (access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE | Opcodes.ACC_STATIC)) != 0) {
                    return null;
                }
                Listing recorder = new Listing();
                return new MethodVisitor(Opcodes.ASM9, recorder) {
                    @Override
                    public void visitEnd() {
                        List<Arm> arms = arms(name, recorder.items);
                        if (!arms.isEmpty()) {
                            byMethod.put(name, arms);
                        }
                    }
                };
            }
        }, ClassReader.SKIP_FRAMES);
        return byMethod;
    }

    private static void missed(ClassLoader loader, String dotted, Map<String, List<Arm>> byMethod) {
        missed(loader, dotted, byMethod.values().stream().flatMap(List::stream).mapToInt(arm -> arm.line).distinct().sorted().toArray());
    }

    private static void missed(ClassLoader loader, String dotted, int[] lines) {
        if (!Hook.isLeftOut(dotted)) { // a page left out has no call of the log at all
            MISSED.computeIfAbsent(loader, l -> new ConcurrentHashMap<>()).put(dotted, lines);
        }
    }

    /** The lines of the defaults of a page class that are expressions and have no probe: they are not logged, whether they run or not. */
    public static int[] missedLines(Class<?> pageClass) {
        ClassLoader loader = pageClass.getClassLoader();
        Map<String, int[]> byClass = loader == null ? null : MISSED.get(loader);
        int[] found = byClass == null ? null : byClass.get(pageClass.getName());
        return found == null ? new int[0] : found.clone();
    }

    private static final String HIT = "ud$hit";
    private static final String HIT_DESC = "(L" + PAGE_CONTEXT + ";Ljava/lang/Object;ILjava/lang/String;)V";

    /**
     * Adds to the page the method the probes call: {@code if (defaultArgument == Constants.EMPTY_OBJECT_ARRAY) pc.exeLogStart(offset, id)}. That
     * array is what the real calls of a function pass as the default of their argument, once UDFImpl is patched (see {@link DefaultGate}); a
     * metadata walk, a dump or any other caller passes null or Lucee's null, and the probe does not log.
     */
    private static void addHit(ClassVisitor cv, String owner) {
        MethodVisitor m = cv.visitMethod(Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC, HIT, HIT_DESC, null, null);
        Label end = new Label();
        m.visitCode();
        m.visitVarInsn(Opcodes.ALOAD, 2);
        m.visitFieldInsn(Opcodes.GETSTATIC, DefaultGate.MARKER_OWNER, DefaultGate.MARKER_FIELD, DefaultGate.MARKER_DESC);
        m.visitJumpInsn(Opcodes.IF_ACMPNE, end);
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitVarInsn(Opcodes.ILOAD, 3);
        m.visitVarInsn(Opcodes.ALOAD, 4);
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, PAGE_CONTEXT, "exeLogStart", "(ILjava/lang/String;)V", false);
        m.visitLabel(end);
        m.visitFrame(Opcodes.F_NEW, 5, new Object[] {owner, PAGE_CONTEXT, "java/lang/Object", Opcodes.INTEGER, "java/lang/String"}, 0, new Object[0]);
        m.visitInsn(Opcodes.RETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
    }

    /** Forgets the offsets of a class that is defined again before it is probed (a page whose new compilation has no expression default). */
    static void forget(ClassLoader loader, String internalName) {
        for (Map<ClassLoader, Map<String, int[]>> known : Arrays.asList(WRITTEN, MISSED)) {
            Map<String, int[]> byClass = known.get(loader);
            if (byClass != null) {
                byClass.remove(internalName.replace('/', '.'));
            }
        }
    }
}
