/**
 * The text of a source file as Lucee's offsets count it: decoded by its byte order mark (UTF-8, UTF-16), else with the charset the engine reads
 * the file with (its template charset, or the file's pageencoding), without the mark (the Java ones are analysis/SourceText.java and
 * analysis/EngineCharset.java).
 */
component {

    /** @charset the charset of a file without a byte order mark; UTF-8 when empty */
    string function decode(required binary bytes, string charset = "") {
        var mark = byteOrderMark(arguments.bytes);
        var name = len(mark) ? mark : len(arguments.charset) ? arguments.charset : "UTF-8";
        var text = charsetEncode(arguments.bytes, name);
        return len(text) && asc(left(text, 1)) == 65279 ? mid(text, 2, len(text)) : text;
    }

    /** The text of the file, decoded as this engine reads it. */
    string function read(required string path) {
        var bytes = fileReadBinary(arguments.path);
        return decode(bytes, charsetOf(arguments.path, bytes));
    }

    /**
     * The charset this engine reads the file with, when it is not UTF-8 and it can matter (no byte order mark, a byte above 127 or a NUL): "" else.
     * The engine's compiler parses the file and tells: nothing of pageencoding is read here. When it cannot say, the server's template
     * charset is assumed, stderr gets a line and how.assumed is set.
     */
    string function charsetOf(required string path, required binary bytes, struct how = {}) {
        var ascii = charsetEncode(arguments.bytes, "US-ASCII");
        // a byte above 127, or a NUL (UTF-16 has no other sign of it); chr(0) is an empty string in Lucee
        var nul = charsetEncode(binaryDecode("00", "hex"), "US-ASCII");
        if (len(byteOrderMark(arguments.bytes)) || !find(chr(65533), ascii) && !find(nul, ascii)) {
            return "";
        }
        try {
            var context = getPageContext();
            var config = context.getConfig();
            var source = context.toPageSource(config.getResource(arguments.path), nullValue());
            try {
                var tags = config.getTLDs();
                var functions = config.getFLDs();
            } catch (any e) {
                // engines whose libraries are asked for by dialect (1: CFML)
                var tags = config.getTLDs(1);
                var functions = config.getFLDs(1);
            }
            var name = config.getCompiler().transform(config, source, tags, functions, false, false).getSourceCode().getCharset().name();
            return name == "UTF-8" ? "" : name;
        } catch (any e) {
            arguments.how.assumed = true;
            var assumed = "UTF-8";
            try {
                assumed = getPageContext().getConfig().getTemplateCharset().toString();
            } catch (any ignored) {
                // no configuration to ask either
            }
            systemOutput("lucee-coverage: the engine cannot say which charset it reads " & arguments.path & " with (" & left(e.message, 160) & "): " & assumed & " is assumed", true, true);
            return assumed == "UTF-8" ? "" : assumed;
        }
    }

    private string function byteOrderMark(required binary bytes) {
        var hex = len(arguments.bytes) >= 2 ? uCase(left(binaryEncode(arguments.bytes, "hex"), 6)) : "";
        return left(hex, 4) == "FEFF" ? "UTF-16BE" : left(hex, 4) == "FFFE" ? "UTF-16LE" : hex == "EFBBBF" ? "UTF-8" : "";
    }

}
