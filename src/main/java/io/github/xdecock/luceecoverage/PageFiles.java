package io.github.xdecock.luceecoverage;

import java.io.File;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The part of {@link Coverage#fileHits(String)} and {@link Coverage#recompile(String)} that talks to the engine: from the canonical path of a
 * source file to the page sources Lucee holds for it (one per mapping that reaches its folder) and their compiled classes. Everything is
 * reflection (the agent lives outside Lucee's class loaders, and the bundle does not import the engine's internals), and every lookup is a
 * public method that exists on Lucee 5.3 to 8.0.
 *
 * It needs the page context of the calling request: the mappings in force are the application's and the server's, as for the page the
 * request would run. A thread that is not a Lucee request gets a {@code lucee.coverage.page} error saying so.
 *
 * The path comes from the caller and is not to be taken from request input without checking, but it is bounded here: after symlinks and
 * {@code ..} are resolved it must be a regular file under the physical folder of a mapping of the request, with an extension the engine runs
 * as CFML ({@code lucee.runtime.config.Constants.getExtensions()}); otherwise a {@code lucee.coverage.page} error names the rule.
 */
final class PageFiles {

    /** The type a CFML caller catches. */
    static final String ERROR_TYPE = "lucee.coverage.page";

    private PageFiles() {
    }

    /** What went wrong with a page: thrown as a Lucee error of type {@code lucee.coverage.page} when there is an engine, as this class otherwise. */
    static final class PageError extends RuntimeException {
        private static final long serialVersionUID = 1L;

        PageError(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** The error to throw: a CFML {@code catch (type = "lucee.coverage.page")} sees it with that type; a Java caller sees a {@link PageError}. */
    static RuntimeException error(Object pc, String message, Throwable cause) {
        if (pc != null) {
            try {
                Class<?> type = Class.forName("lucee.runtime.exp.CustomTypeException", true, pc.getClass().getClassLoader());
                // (message, detail, errorCode, customType, subType)
                Object exception = type.getConstructor(String.class, String.class, String.class, String.class, String.class)
                    .newInstance(message, "", "", ERROR_TYPE, "");
                if (cause != null) {
                    ((Throwable) exception).initCause(cause);
                }
                return sneaky((Throwable) exception);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
                // a PageError below
            }
        }
        return new PageError(message, cause);
    }

    /** Lets a checked exception of the engine (a PageException) travel through a method that declares none: Lucee catches it by its type. */
    @SuppressWarnings("unchecked")
    private static <T extends Throwable> RuntimeException sneaky(Throwable t) throws T {
        throw (T) t;
    }

    /** The page context of the calling thread, or null when it is not a Lucee request. */
    static Object pageContext() {
        for (ClassLoader loader : loaders()) {
            try {
                Class<?> local = Class.forName("lucee.runtime.engine.ThreadLocalPageContext", true, loader);
                Object pc = local.getMethod("get").invoke(null);
                if (pc != null) {
                    return pc;
                }
            } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
                // the next loader
            }
        }
        return null;
    }

    private static List<ClassLoader> loaders() {
        List<ClassLoader> found = new ArrayList<>();
        ClassLoader context = Thread.currentThread().getContextClassLoader();
        if (context != null) {
            found.add(context);
        }
        if (Coverage.class.getClassLoader() != null && !found.contains(Coverage.class.getClassLoader())) {
            found.add(Coverage.class.getClassLoader());
        }
        return found;
    }

    /** A public (or declared) method of the object or of its supertypes, by name and number of arguments; null when there is none. */
    static Method method(Object target, String name, Object... arguments) {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            Method found = declared(type, name, arguments, new IdentityHashMap<Class<?>, Boolean>());
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static Method declared(Class<?> type, String name, Object[] arguments, Map<Class<?>, Boolean> seen) {
        if (type == null || seen.put(type, Boolean.TRUE) != null) {
            return null;
        }
        Method[] all;
        try {
            all = type.getDeclaredMethods(); // not getMethods(): it fails with a NoClassDefFoundError on the page context of Lucee 7.0.0.294
        } catch (LinkageError e) {
            return null;
        }
        for (Method m : all) {
            if (m.getName().equals(name) && accepts(m.getParameterTypes(), arguments) && !m.isBridge() && java.lang.reflect.Modifier.isPublic(m.getModifiers())) {
                try {
                    m.setAccessible(true);
                } catch (RuntimeException e) {
                    // public method of a public class: no need
                }
                return m;
            }
        }
        for (Class<?> parent : type.getInterfaces()) {
            Method found = declared(parent, name, arguments, seen);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /** Whether the parameter types take these arguments (a Boolean for a boolean, an Integer for an int). */
    private static boolean accepts(Class<?>[] types, Object[] args) {
        if (types.length != args.length) {
            return false;
        }
        for (int i = 0; i < types.length; i++) {
            Class<?> type = types[i];
            Object arg = args[i];
            if (arg == null) {
                if (type.isPrimitive()) {
                    return false;
                }
            } else if (type.isPrimitive()) {
                if (!((type == boolean.class && arg instanceof Boolean) || (type == int.class && arg instanceof Integer))) {
                    return false;
                }
            } else if (!type.isInstance(arg)) {
                return false;
            }
        }
        return true;
    }

    static Object call(Object target, String name, Object... args) throws Exception {
        Method m = method(target, name, args);
        if (m == null) {
            throw new NoSuchMethodException(target.getClass().getName() + "." + name + "/" + args.length);
        }
        try {
            return m.invoke(target, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) {
                throw (Exception) cause;
            }
            throw e;
        }
    }

    /** Used only when the engine does not tell which extensions are CFML. */
    private static final String[] FALLBACK_EXTENSIONS = {"cfm", "cfml", "cfc", "cfs"};

    /** The extensions of the files the engine runs as CFML (lucee.runtime.config.Constants.getExtensions(), on 5.3 to 8.0), else a fixed list. */
    static String[] cfmlExtensions(Object pc) {
        if (pc != null) {
            try {
                Class<?> constants = Class.forName("lucee.runtime.config.Constants", true, pc.getClass().getClassLoader());
                Object found = constants.getMethod("getExtensions").invoke(null);
                if (found instanceof String[] && ((String[]) found).length > 0) {
                    return (String[]) found;
                }
            } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
                // the fixed list below
            }
        }
        return FALLBACK_EXTENSIONS;
    }

    /**
     * The rules a path must meet before the engine is asked about it (the path is the caller's, and reading a page reads the file): it lies under
     * the physical folder of a mapping of the request (the path is canonical: symlinks and {@code ..} are resolved, so a link that leads out of a
     * mapping does not count), when it exists it is a regular file, and it has an extension the engine runs as CFML. The mapping is checked first,
     * and outside the mappings the message names the path as it was asked and nothing else: whether there is something there, or where a link
     * leads, is not told. Messages name the rule and say nothing of the file's content.
     *
     * @param asked     the path as the caller gave it
     * @param canonical its canonical form
     * @param mustExist whether there has to be a file (not for a recompile: the file of a page may be gone)
     */
    static void checkSource(Object pc, String asked, String canonical, boolean mustExist) {
        try {
            if (pageSources(pc, canonical).isEmpty()) {
                throw error(pc, "The file " + asked + " is not under a mapping of this request (the application's or the server's): Lucee cannot load it as a page", null);
            }
        } catch (Exception e) {
            if (isOurs(e)) {
                throw sneakyRuntime(e);
            }
            throw error(pc, "The mappings of this request cannot be read: " + oneLine(e), e);
        }
        File file = new File(canonical);
        if (mustExist && !file.exists()) {
            throw error(pc, "fileHits: there is no file " + canonical, null);
        }
        if (file.exists() && !file.isFile()) {
            throw error(pc, "The path " + canonical + " is not a regular file", null);
        }
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        String extension = dot < 0 ? "" : name.substring(dot + 1);
        boolean cfml = false;
        for (String known : cfmlExtensions(pc)) {
            cfml |= known.equalsIgnoreCase(extension);
        }
        if (!cfml) {
            throw error(pc, "The file " + canonical + " is not a CFML file (its extension is not one the engine runs)", null);
        }
    }

    /** The canonical path of what a caller asked for, or a {@code lucee.coverage.page} error. */
    private static String resolve(Object pc, String path) {
        try {
            return Recorder.canonical(path);
        } catch (UncheckedIOException e) {
            throw error(pc, e.getMessage(), e);
        }
    }

    /** The mappings of a request (the application's and the server's, of the three kinds) that point at a folder, with the folder canonical and ending in a slash. */
    private static List<Object[]> mappings(Object pc) throws Exception {
        Object config = call(pc, "getConfig");
        Object application = call(pc, "getApplicationContext");
        List<Object[]> found = new ArrayList<>();
        Object[][] sources = {{application, "getMappings"}, {config, "getMappings"}, {application, "getComponentMappings"}, {config, "getComponentMappings"},
            {application, "getCustomTagMappings"}, {config, "getCustomTagMappings"}};
        Map<String, Boolean> seen = new java.util.HashMap<>();
        for (Object[] source : sources) {
            Object list;
            try {
                list = source[0] == null ? null : call(source[0], (String) source[1]);
            } catch (Exception e) {
                continue; // an engine or an application without this list
            }
            if (list == null) {
                continue;
            }
            List<Object> each = new ArrayList<>();
            if (list instanceof Object[]) {
                each.addAll(java.util.Arrays.asList((Object[]) list));
            } else if (list instanceof Collection) {
                each.addAll((Collection<?>) list);
            } else if (list instanceof Map) {
                each.addAll(((Map<?, ?>) list).values());
            }
            for (Object mapping : each) {
                try {
                    if (!Boolean.TRUE.equals(call(mapping, "hasPhysical"))) {
                        continue;
                    }
                    Object physical = call(mapping, "getPhysical");
                    String dir = new File(String.valueOf(call(physical, "getAbsolutePath"))).getCanonicalPath().replace('\\', '/');
                    if (!dir.endsWith("/")) {
                        dir += "/";
                    }
                    if (seen.put(call(mapping, "getVirtual") + "|" + dir, Boolean.TRUE) == null) {
                        found.add(new Object[] {mapping, dir});
                    }
                } catch (Exception e) {
                    // a mapping that cannot say where it is is not a candidate
                }
            }
        }
        return found;
    }

    /** The page sources Lucee holds (or would create) for a file: one per mapping whose folder contains it. */
    static List<Object> pageSources(Object pc, String canonicalPath) throws Exception {
        String slashed = canonicalPath.replace('\\', '/');
        List<Object> sources = new ArrayList<>();
        for (Object[] entry : mappings(pc)) {
            String dir = (String) entry[1];
            if (!slashed.startsWith(dir)) {
                continue;
            }
            try {
                Object source = call(entry[0], "getPageSource", "/" + slashed.substring(dir.length()));
                if (source != null && !containsSame(sources, source)) {
                    sources.add(source);
                }
            } catch (Exception e) {
                // not reachable through this mapping (an archive, a case difference): not a candidate
            }
        }
        return sources;
    }

    private static boolean containsSame(List<Object> list, Object item) {
        for (Object o : list) {
            if (o == item) {
                return true;
            }
        }
        return false;
    }

    /** The class of the page a source holds, or null when it is not loaded. */
    private static Class<?> loadedClass(Object source) throws Exception {
        if (!Boolean.TRUE.equals(call(source, "isLoad"))) {
            return null;
        }
        Object page = call(source, "getPage");
        return page == null ? null : page.getClass();
    }

    /**
     * The compiled pages of a file: the ones loaded through each mapping that reaches it. A source that is loaded is asked again for its page
     * (as a request would: the engine recompiles a file that changed, per its inspect setting); when none is loaded the first mapping loads it
     * (compiles it): a file nobody ran has pages with no hit, not an error.
     */
    static List<Class<?>> pageClasses(Object pc, String canonicalPath) throws Exception {
        List<Object> sources = pageSources(pc, canonicalPath);
        if (sources.isEmpty()) {
            throw error(pc, "The file " + canonicalPath + " is not under a mapping of this request (the application's or the server's): Lucee cannot load it as a page", null);
        }
        List<Class<?>> classes = new ArrayList<>();
        for (Object source : sources) {
            if (loadedClass(source) != null) {
                classes.add(loadPage(pc, source, canonicalPath).getClass());
            }
        }
        if (classes.isEmpty()) {
            classes.add(loadPage(pc, sources.get(0), canonicalPath).getClass());
        }
        // the same class twice (two mappings of one folder share their pages): once
        List<Class<?>> distinct = new ArrayList<>();
        for (Class<?> c : classes) {
            if (!distinct.contains(c)) {
                distinct.add(c);
            }
        }
        return distinct;
    }

    private static Object loadPage(Object pc, Object source, String canonicalPath) {
        try {
            Object page = call(source, "loadPage", pc, Boolean.FALSE);
            if (page == null) {
                throw error(pc, "The page of " + canonicalPath + " could not be loaded", null);
            }
            return page;
        } catch (Exception e) {
            if (isOurs(e)) {
                throw sneakyRuntime(e);
            }
            throw error(pc, "The page of " + canonicalPath + " cannot be loaded: " + oneLine(e), e);
        }
    }

    /** Whether an exception is one {@link #error} made (a lucee.coverage.page error that must travel on as it is). */
    static boolean isOurs(Throwable e) {
        return e instanceof PageError || (e.getClass().getName().equals("lucee.runtime.exp.CustomTypeException") && e instanceof Exception && ERROR_TYPE.equals(typeOf((Exception) e)));
    }

    private static String typeOf(Exception e) {
        try {
            return String.valueOf(call(e, "getCustomTypeAsString"));
        } catch (Exception ignored) {
            return "";
        }
    }

    static RuntimeException sneakyRuntime(Throwable e) {
        return sneaky(e);
    }

    private static String oneLine(Throwable t) {
        String message = t.getMessage();
        String text = t.getClass().getSimpleName() + (message == null ? "" : ": " + message);
        text = text.replaceAll("\\s+", " ").trim();
        return text.length() > 300 ? text.substring(0, 300) : text;
    }

    /** The engine's version, as the tests of the offsets need it ({@code 7.1.2.195}); "" when it cannot be told. */
    static String engineVersion() {
        for (ClassLoader loader : loaders()) {
            try {
                Class<?> factory = Class.forName("lucee.loader.engine.CFMLEngineFactory", true, loader);
                Object engine = factory.getMethod("getInstance").invoke(null);
                Object info = call(engine, "getInfo");
                return String.valueOf(call(info, "getVersion"));
            } catch (Exception | LinkageError e) {
                // the next loader
            }
        }
        return "";
    }

    /**
     * How many characters too far the engine counts the offsets of a script component: Lucee 5.3 to 6.1 count them from an internal
     * {@code <cfscript>} wrapper, 10 characters before the file; 6.2 and later are exact. What Coverage.cfc's scriptOffsetShift() says.
     * An engine whose version cannot be read is taken as a recent one.
     */
    static int scriptShift() {
        String version = engineVersion();
        String[] parts = version.split("\\.");
        try {
            int major = Integer.parseInt(parts[0]);
            int minor = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
            return major < 6 || (major == 6 && minor < 2) ? 10 : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** A struct of the engine (ordered, and read with {@code .key} from CFML) when there is one, else a LinkedHashMap. */
    static Map<String, Object> struct() {
        for (ClassLoader loader : loaders()) {
            try {
                Class<?> factory = Class.forName("lucee.loader.engine.CFMLEngineFactory", true, loader);
                Object engine = factory.getMethod("getInstance").invoke(null);
                Object creation = call(engine, "getCreationUtil");
                Object struct;
                try {
                    struct = call(creation, "createStruct", "linked");
                } catch (Exception e) {
                    struct = call(creation, "createStruct");
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> map = (Map<String, Object>) struct;
                return map;
            } catch (Exception | LinkageError e) {
                // the next loader
            }
        }
        return new LinkedHashMap<>();
    }

    /** Whether this engine can forget one page: its page sources have a {@code flush()} (Lucee 5.3 to 8.0 all do: verified). */
    static boolean canFlush() {
        Object pc = pageContext();
        if (pc == null) {
            return false;
        }
        try {
            // the page source class is the engine's: ask the first mapping for a page source and see whether it has the method
            for (Object[] entry : mappings(pc)) {
                Object source = call(entry[0], "getPageSource", "/lucee-coverage-capability-probe.cfm");
                return source != null && method(source, "flush") != null;
            }
        } catch (Exception e) {
            // false below
        }
        return false;
    }

    /**
     * Makes the next request for a file read it again: every page source that reaches it (one per mapping of the request) is flushed, which
     * drops the page from the pool and deletes its compiled class file, so that the engine's own freshness check (the modification date,
     * which a rewrite in the same millisecond or with the date put back does not change) is not consulted. What the recorder holds for the
     * file is forgotten.
     *
     * @return how many page sources were flushed
     */
    static int recompile(String path) {
        Object pc = pageContext();
        if (pc == null) {
            throw error(null, "recompile(" + path + ") needs a Lucee request: it is called from a thread that is not one", null);
        }
        String canonical = resolve(pc, path);
        checkSource(pc, path, canonical, false);
        try {
            List<Object> sources = pageSources(pc, canonical);
            if (sources.isEmpty()) {
                throw error(pc, "The file " + canonical + " is not under a mapping of this request (the application's or the server's): Lucee cannot load it as a page", null);
            }
            List<Class<?>> old = new ArrayList<>();
            for (Object source : sources) {
                Class<?> loaded = loadedClass(source);
                if (loaded != null) {
                    old.add(loaded);
                }
            }
            for (Object source : sources) {
                call(source, "flush");
            }
            Recorder.state().forget(canonical, old);
            io.github.xdecock.luceecoverage.analysis.EngineCharset.forget(canonical);
            Coverage.recompiled();
            return sources.size();
        } catch (Exception e) {
            if (isOurs(e)) {
                throw sneakyRuntime(e);
            }
            throw error(pc, "recompile(" + canonical + ") failed: " + oneLine(e), e);
        }
    }

    /**
     * Everything the recorder has for a file, in one read: see {@link Coverage#fileHits(String)}.
     */
    static Map<String, Object> fileHits(String path) {
        Object pc = pageContext();
        if (pc == null) {
            throw error(null, "fileHits(" + path + ") needs a Lucee request: it is called from a thread that is not one", null);
        }
        String canonical = resolve(pc, path);
        checkSource(pc, path, canonical, true);
        try {
            Coverage.PageHits hits = Coverage.pageHitsOf(pageClasses(pc, canonical), canonical, scriptShift());
            return shape(hits);
        } catch (Exception e) {
            if (isOurs(e)) {
                throw sneakyRuntime(e);
            }
            throw error(pc, "fileHits(" + canonical + ") failed: " + oneLine(e), e);
        }
    }

    /** {offsets: {"<offset>": hits}, lines: {"<line>": hits}, crc32, instrumented}, the offsets in source order, as a struct of the engine when there is one. */
    static Map<String, Object> shape(Coverage.PageHits hits) {
        Map<String, Object> offsets = struct();
        hits.getOffsets().forEach((offset, count) -> offsets.put(String.valueOf(offset), count));
        // The engine's line rule, not a second one: PageHits.getLines() is what lines( path ) of Coverage.cfc reports for the same file.
        Map<String, Object> lines = struct();
        hits.getLines().forEach((line, count) -> lines.put(String.valueOf(line), count));
        Map<String, Object> out = struct();
        out.put("offsets", offsets);
        out.put("lines", lines);
        out.put("crc32", hits.getCrc32());
        out.put("instrumented", hits.isInstrumented());
        if (!hits.getCharset().isEmpty()) { // only when the file is not read as UTF-8
            out.put("charset", hits.getCharset());
        }
        if (hits.isCharsetAssumed()) {
            out.put("charsetAssumed", true);
        }
        if (!hits.getDefaultsNotLogged().isEmpty()) { // only then: see the reason not-probed
            out.put("defaultsNotLogged", new ArrayList<>(hits.getDefaultsNotLogged()));
        }
        return out;
    }
}
