/**
 * The line of the "if" of an else if. The parser gives an else if no position, only its test has one, and the test of a multi-line
 * "else if (" starts on the next line. The keyword is found by reading the source back from the start of the test: blanks, opening
 * brackets and comments are skipped until the word "if". When what is there is not that (anything else), the line of the test is
 * kept, which is what was reported before. The Java port is analysis/ElseIf.java.
 */
component {

    /** @path the file, read at first use (a byte order mark is not part of the text: the parser's offsets do not count it) */
    function init(required string path) {
        variables.path = arguments.path;
        variables.text = "";
        variables.loaded = false;
    }

    /**
     * @offset 0-based offset of the start of the test
     * @line   1-based line of that offset
     * @return the line of the if keyword before it, or the line given
     */
    numeric function line(required numeric offset, required numeric line) {
        var t = source();
        if (arguments.offset <= 0 || arguments.offset > len(t)) {
            return arguments.line;
        }
        if (!structKeyExists(variables, "comments")) {
            variables.comments = new Comments(t);
        }
        var p = arguments.offset; // the 0-based offset of the char after the last one read: mid(t, p, 1) is the char before
        while (true) {
            p = variables.comments.skipBack(p);
            if (p > 0 && mid(t, p, 1) == "(") {
                p--;
            } else {
                break;
            }
        }
        if (p < 2 || lCase(mid(t, p - 1, 2)) != "if" || (p > 2 && reFind("[A-Za-z0-9_$]", mid(t, p - 2, 1)) > 0)) {
            return arguments.line;
        }
        var breaks = 0;
        for (var i = p - 1; i <= arguments.offset; i++) {
            // a line ends at a line feed, or at a carriage return that has none after it
            var c = mid(t, i, 1);
            if (c == chr(10) || (c == chr(13) && mid(t, i + 1, 1) != chr(10))) {
                breaks++;
            }
        }
        return arguments.line - breaks;
    }

    /** The text of the file as the parser read it (empty when it cannot be read). */
    string function text() {
        return source();
    }

    private string function source() {
        if (!variables.loaded) {
            try {
                variables.text = new SourceText().decode(fileReadBinary(variables.path));
            } catch (any e) {
                // the line of the condition is kept: not a reason to lose the decisions of the file
                variables.text = "";
            }
            variables.loaded = true;
        }
        return variables.text;
    }

}
