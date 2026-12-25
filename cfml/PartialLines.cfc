/**
 * The lines where Lucee logs a line as run but a statement on it did not (the reference; the Java port is analysis/PartialLines.java).
 *
 * lines( path ) adds the hits of the statements that start on a line, so a line of  f = function() { return 1; };  reads 1 after the
 * assignment ran, whether the function was called or not: the body is a statement of its own (its own offset, its own count) on the
 * same line. Nothing is guessed: a line is partial when two or more statements start on it (the offsets Lucee logs, the ones that give
 * lines()) and some of them ran and some did not. No parse of the source is needed, so it is the same on every engine. It says "a
 * statement that starts on this line never ran", not which part of the line it is: it does not know a statement that ran to have run to
 * its end, and the statements that ran are not told apart.
 */
component {

    /**
     * @offsets struct: statement offset (0-based, as a string key) -> hits, as lines() reads them
     * @source  the text of the file as the recorder reads it (UTF-8; a byte order mark, which the offsets do not count, is left out)
     * @return array of {line, reason: "statements-not-run", statements, notRun}, by line
     */
    array function find(required struct offsets, required string source) {
        var starts = [0]; // 0-based offset of the start of each line
        var text = createObject("java", "java.lang.String").init(arguments.source);
        if (text.startsWith(chr(65279))) {
            text = text.substring(1);
        }
        // a line ends at a line feed, a carriage return or both: the carriage returns alone are read as line feeds (same length)
        text = text.replaceAll("\r(?!\n)", chr(10));
        var at = text.indexOf(chr(10)); // 0-based, -1 when there is none
        while (at >= 0) {
            starts.append(at + 1);
            at = text.indexOf(chr(10), at + 1);
        }
        var byLine = {};
        for (var key in arguments.offsets) {
            var line = lineOf(starts, val(key));
            if (!structKeyExists(byLine, line)) {
                byLine[line] = {"statements": 0, "notRun": 0, "ran": 0};
            }
            byLine[line].statements++;
            if (arguments.offsets[key] > 0) {
                byLine[line].ran++;
            } else {
                byLine[line].notRun++;
            }
        }
        var found = [];
        for (var line in structKeyArray(byLine).sort("numeric")) {
            if (byLine[line].notRun > 0 && byLine[line].ran > 0) {
                found.append({"line": val(line), "reason": "statements-not-run", "statements": byLine[line].statements, "notRun": byLine[line].notRun});
            }
        }
        return found;
    }

    // 1-based line of a 0-based offset: the last line that starts at or before it
    private numeric function lineOf(required array starts, required numeric offset) {
        var low = 1;
        var high = arrayLen(arguments.starts);
        while (low < high) {
            var mid = int((low + high + 1) / 2);
            if (arguments.starts[mid] <= arguments.offset) {
                low = mid;
            } else {
                high = mid - 1;
            }
        }
        return low;
    }
}
