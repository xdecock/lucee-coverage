/**
 * The text of a source file as Lucee's offsets count it: decoded by its byte order mark (UTF-8, UTF-16), else as UTF-8, without the mark
 * (the Java one is analysis/SourceText.java).
 */
component {

    string function decode(required binary bytes) {
        var mark = len(arguments.bytes) >= 2 ? uCase(left(binaryEncode(arguments.bytes, "hex"), 4)) : "";
        var charset = mark == "FEFF" ? "UTF-16BE" : mark == "FFFE" ? "UTF-16LE" : "UTF-8";
        var text = charsetEncode(arguments.bytes, charset);
        return len(text) && asc(left(text, 1)) == 65279 ? mid(text, 2, len(text)) : text;
    }

}
