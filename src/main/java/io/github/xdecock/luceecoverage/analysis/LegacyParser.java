package io.github.xdecock.luceecoverage.analysis;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Paths;


/**
 * The parse of a source on the Lucee engines that have no {@code astFromPath} (5.3 to 7.0.0.295), by reflection: the compiler of the engine
 * ({@code ConfigWebPro.getCompiler()}, a {@code CFMLCompilerImpl}) transforms a page source into its {@code Page}, the statements with
 * their positions, and {@link LegacyTree} copies that into the tree {@code astFromPath} gives. Nothing of the engine is linked or kept; no thread is
 * created; the compile runs in the caller's thread, which must be a request or a CFML thread (it has a page context). Only the decisions of
 * the statements can be found in that tree: see docs/java-analysis.md.
 */
public final class LegacyParser {

    private static final String PAGE_CONTEXT = "lucee.runtime.PageContext";
    private static final String THREAD_LOCAL = "lucee.runtime.engine.ThreadLocalPageContext";
    private static final String CONFIG = "lucee.runtime.config.Config";
    private static final String COMPILER = "lucee.runtime.compiler.CFMLCompilerImpl";
    /** the dialect of the tag libraries (CFMLEngine.DIALECT_CFML) on the engines whose libraries are asked for by dialect */
    private static final Integer DIALECT_CFML = 1;

    private LegacyParser() {
    }

    /** Whether the engine of this class can parse a source this way: it has the compiler and a way to reach the page context. */
    public static boolean available(Class<?> hint) {
        ClassLoader loader = loader(hint);
        if (loader == null) {
            return false;
        }
        try {
            Class.forName(THREAD_LOCAL, false, loader);
            Class.forName(PAGE_CONTEXT, false, loader);
            Class.forName(COMPILER, false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /**
     * The parse of a source as an astFromPath-shaped tree (maps and lists, see {@link LegacyTree}).
     *
     * @throws IllegalStateException when the source cannot be parsed or the engine does not answer as expected; never anything else
     */
    public static Object tree(Class<?> hint, String path) {
        try {
            Object page = page(loader(hint), path);
            return LegacyTree.convert(page, sourceLength(path, charsetOf(page)));
        } catch (IllegalStateException e) {
            throw e;
        } catch (RuntimeException | LinkageError e) {
            throw new IllegalStateException("the parse of the engine is not as expected: " + e, e);
        }
    }

    /** The length of the source in characters (the engine's own count is in bytes for a file that is not ASCII): what Lucee's offsets are compared to. */
    private static int sourceLength(String path, Charset charset) {
        try {
            return SourceText.raw(Files.readAllBytes(Paths.get(path)), charset).length();
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("cannot read " + path + ": " + e, e);
        }
    }

    /** The charset the engine reads the file with, by parsing it; throws when it cannot say. */
    static Charset charset(ClassLoader loader, String path) {
        return charsetOf(page(loader == null ? loader((Class<?>) null) : loader, path));
    }

    /** The server's template charset, the one of a file that declares none; null when the engine cannot be asked. */
    static Charset templateCharset(ClassLoader loader) {
        try {
            ClassLoader engine = loader == null ? loader((Class<?>) null) : loader;
            Object pageContext = Class.forName(THREAD_LOCAL, true, engine).getMethod("get").invoke(null);
            Object config = Reflect.callOn(pageContext, PAGE_CONTEXT, "getConfig");
            return (Charset) Reflect.callOn(config, CONFIG, "getTemplateCharset");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    private static Charset charsetOf(Object page) {
        return (Charset) Reflect.call(Reflect.call(page, "getSourceCode"), "getCharset");
    }

    private static ClassLoader loader(Class<?> hint) {
        if (hint != null && hint.getClassLoader() != null) {
            return hint.getClassLoader();
        }
        return Thread.currentThread().getContextClassLoader();
    }

    /** The {@code Page} of the file: the engine's own transformation of its source, with the libraries of the engine's configuration. */
    private static Object page(ClassLoader loader, String path) {
        Object pageContext;
        try {
            pageContext = Class.forName(THREAD_LOCAL, true, loader).getMethod("get").invoke(null);
        } catch (ReflectiveOperationException | LinkageError e) {
            throw new IllegalStateException("no page context to parse with: " + e, e);
        }
        if (pageContext == null) {
            throw new IllegalStateException("no page context in this thread: the parse needs a request");
        }
        Object config = Reflect.callOn(pageContext, PAGE_CONTEXT, "getConfig");
        Object resource = Reflect.callOn(config, CONFIG, "getResource", path);
        Object source = Reflect.callOn(pageContext, PAGE_CONTEXT, "toPageSource", resource, null);
        Object compiler = Reflect.call(config, "getCompiler");
        // the libraries: one array (or one object) of the configuration, or one per dialect from 6.1 on
        Object tags = Reflect.has(config, "getTLDs") ? Reflect.call(config, "getTLDs") : Reflect.call(config, "getTLDs", DIALECT_CFML);
        Object functions = Reflect.has(config, "getFLDs") ? Reflect.call(config, "getFLDs") : Reflect.call(config, "getFLDs", DIALECT_CFML);
        Object page = Reflect.call(compiler, "transform", config, source, tags, functions, Boolean.FALSE, Boolean.FALSE);
        if (page == null) {
            throw new IllegalStateException("the engine gave no page for " + path);
        }
        return page;
    }
}
