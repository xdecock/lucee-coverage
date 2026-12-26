/**
 * Reads past blanks and comments in a script source, backward or forward. Offsets are 0-based; a position is the offset of the char
 * after the one last read. The Java port is analysis/Comments.java.
 */
component {

    variables.BLANKS = " " & chr(9) & chr(10) & chr(13) & chr(12);

    function init(required string text) {
        variables.t = arguments.text;
        variables.n = len(arguments.text);
        // where each line starts, and for the lines looked at where its // comment starts (-1: none): a line is read once
        variables.starts = [];
        variables.commentAt = {};
    }

    /** The position after the last char that is neither a blank nor in a comment, reading back from p. */
    numeric function skipBack(required numeric p) {
        var p = arguments.p;
        while (true) {
            while (p > 0 && find(mid(variables.t, p, 1), variables.BLANKS)) {
                p--;
            }
            if (p >= 2 && mid(variables.t, p - 1, 2) == "*/") {
                var open = 0;
                for (var i = p - 2; i >= 1; i--) {
                    if (mid(variables.t, i, 2) == "/*") {
                        open = i;
                        break;
                    }
                }
                if (open < 1) {
                    return p;
                }
                p = open - 1;
                continue;
            }
            var comment = lineComment(p);
            if (comment < 0) {
                return p;
            }
            p = comment;
        }
    }

    /** The position of the first char that is neither a blank nor in a comment, reading on from p. */
    numeric function skipForward(required numeric p) {
        var p = arguments.p;
        while (true) {
            while (p < variables.n && find(mid(variables.t, p + 1, 1), variables.BLANKS)) {
                p++;
            }
            var two = mid(variables.t, p + 1, 2);
            if (two == "//") {
                // to the carriage return or line feed that ends the line
                while (p < variables.n && !find(mid(variables.t, p + 1, 1), chr(13) & chr(10))) {
                    p++;
                }
            } else if (two == "/*") {
                var close = find("*/", variables.t, p + 3);
                if (close == 0) {
                    return p;
                }
                p = close + 1;
            } else {
                return p;
            }
        }
    }

    // where a // comment starts (a 0-based offset) on the line that holds the position, before it (outside strings and /* */ comments); -1 when none does
    private numeric function lineComment(required numeric p) {
        if (!arrayLen(variables.starts)) {
            variables.starts.append(0);
            // a carriage return alone ends a line too; replaced one for one, the offsets stay
            var ends = variables.t.replaceAll("\r(?!\n)", chr(10));
            var at = ends.indexOf(chr(10));
            while (at >= 0) {
                variables.starts.append(at + 1);
                at = ends.indexOf(chr(10), at + 1);
            }
        }
        // the last line that starts at or before the position
        var low = 1;
        var high = arrayLen(variables.starts);
        while (low < high) {
            var middle = int((low + high + 1) / 2);
            if (variables.starts[middle] <= arguments.p) {
                low = middle;
            } else {
                high = middle - 1;
            }
        }
        if (!structKeyExists(variables.commentAt, low)) {
            variables.commentAt[low] = firstLineComment(variables.starts[low], low < arrayLen(variables.starts) ? variables.starts[low + 1] - 1 : variables.n);
        }
        var found = variables.commentAt[low];
        return found < arguments.p ? found : -1;
    }

    // the first // of the line [from, end) that is code (0-based offsets); a /* */ that does not close on the line hides the rest of it
    private numeric function firstLineComment(required numeric from, required numeric end) {
        var quote = "";
        var i = arguments.from;
        while (i < arguments.end) {
            var c = mid(variables.t, i + 1, 1);
            if (quote != "") {
                if (c == quote) {
                    quote = "";
                }
            } else if (c == """" || c == "'") {
                quote = c;
            } else if (c == "/" && mid(variables.t, i + 1, 2) == "//") {
                return i;
            } else if (c == "/" && mid(variables.t, i + 1, 2) == "/*") {
                var close = find("*/", variables.t, i + 3);
                if (close == 0 || close + 1 > arguments.end) {
                    return -1;
                }
                i = close;
            }
            i++;
        }
        return -1;
    }

}
