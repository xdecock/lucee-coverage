/**
 * Where the parts of a decision are in the source, as the report underlines them. The parser gives the start of a node and
 * an end that is short for a member access, a call or a struct literal (a.f(1) ends at "a.f(1", url.a at "url"), so a range
 * is completed from the text: the end is extended over what continues the expression (.name, ?.name, a bracket group that is
 * still open, a [...] or (...) that follows), then trimmed. A range that cannot be closed (unbalanced, ambiguous) is not
 * given at all, never a shorter one.
 *
 * Offsets are 0-based characters (UTF-16 units) of the file as it is read, a range is [from, to). A position is a 1-based
 * line and a 1-based column in the same unit, and the offset: a tab is one column, a carriage return before a line feed is the last character of its line.
 */
component {

    variables.HASH = chr(35);
    variables.QUOTES = chr(34) & chr(39);
    variables.BLANKS = " " & chr(9) & chr(10) & chr(13) & chr(12);

    /** @source the text of the file, decoded as the parser read it (a byte order mark is a character) */
    function init(required string source) {
        variables.src = arguments.source;
        variables.n = len(arguments.source);
        variables.starts = [];
        variables.comments = "";
        // where a scan started (and whether with a lead) -> the states it went through, in order: see scan()
        variables.scans = {};
        return this;
    }

    /**
     * The completed and trimmed range of the part that the parser put at [from, to), as {from: {line, column}, to: {line, column}},
     * or an empty struct when it cannot be closed.
     */
    struct function close(required numeric from, required numeric to) {
        var range = complete(arguments.from, arguments.to);
        if (structIsEmpty(range)) {
            return {};
        }
        return {"from": position(range.from), "to": position(range.to)};
    }

    /** The range as offsets ({from, to}), or an empty struct. */
    struct function complete(required numeric from, required numeric to) {
        if (arguments.from < 0 || arguments.to <= arguments.from || arguments.to > variables.n) {
            return {};
        }
        var st = scan(arguments.from, true, arguments.to, variables.n);
        if (st.bad) {
            return {};
        }
        // the parser can start inside a literal (a {} is reported as its closing brace): the opening brackets are just before
        var from = arguments.from;
        for (var closer in st.lead) {
            var before = skipBlanksBack(from);
            if (before < 0 || mid(variables.src, before + 1, 1) != (closer == ")" ? "(" : (closer == "]" ? "[" : "{"))) {
                return {};
            }
            from = before;
        }
        // what is still open is closed by what follows; then what continues the expression is taken, until nothing does
        var guard = 0;
        while (guard++ < 1000) {
            run(st, st.p, true);
            if (st.bad) {
                return {};
            }
            // blanks and comments: what the parser's end can run over (Lucee 8.0 ends a node after the comment of its line)
            var q = skipTrivia(st.p);
            if (q >= variables.n) {
                break;
            }
            var c = mid(variables.src, q + 1, 1);
            if (q == st.p && (c == "(" || c == "[")) {
                run(st, st.p + 1, false);
                continue;
            }
            var dot = c == "." ? q : (c == "?" && mid(variables.src, q + 2, 1) == "." ? q + 1 : -1);
            // Lucee 7.1 ends a static access (a::b, a.b::c) right after the "::" (and the blanks after it): the name is still to come
            var colons = skipBlanksBack(st.p);
            if (colons >= 1 && mid(variables.src, colons, 2) == "::") {
                dot = colons;
            }
            // a chain can be broken after the dot: the name is on the next line
            var name = dot < 0 ? 0 : skipTrivia(dot + 1);
            if (dot < 0 || name >= variables.n || !reFind("[A-Za-z_$]", mid(variables.src, name + 1, 1))) {
                break;
            }
            st.p = name;
            while (st.p < variables.n && reFind("[A-Za-z0-9_$]", mid(variables.src, st.p + 1, 1))) {
                st.p++;
            }
            st.last = st.p;
        }
        // A range ends with its last token and starts with its first: never on a blank or a comment (one inside it is part of it).
        // The end the parser gives can be past a comment (Lucee 8.0: a trailing // comment, a /* */ after the operand).
        var to = st.last >= 0 && st.last < st.p ? st.last : st.p;
        from = skipTrivia(from);
        while (to > from && find(mid(variables.src, to, 1), variables.BLANKS)) {
            to--;
        }
        // The brackets that enclose the part, with blanks and comments between them and it, are its own. When that makes a part that does
        // not conform (a quote in a comment), only the blanks are skipped.
        var range = enclose(from, to, true);
        if (reason(range.from, range.to) != "") {
            range = enclose(from, to, false);
        }
        from = range.from;
        to = range.to;
        // "#a#" is the variable a for the parser: the part is the whole string
        if (from > 0 && to < variables.n && mid(variables.src, from, 1) == variables.HASH && mid(variables.src, to + 1, 1) == variables.HASH) {
            var quote = from > 1 ? mid(variables.src, from - 1, 1) : "";
            if (quote == "" || !find(quote, variables.QUOTES) || mid(variables.src, to + 2, 1) != quote) {
                return {};
            }
            from -= 2;
            to += 2;
        }
        if (to <= from || reason(from, to) != "") {
            return {};
        }
        return {"from": from, "to": to};
    }

    // The range with the brackets around it taken in: a part is always next to an operator of its decision on one side at least, so a part with
    // an opening bracket before it and its closing one after it has them as its own (the parser leaves out the ones of a literal or of a group).
    private struct function enclose(required numeric from, required numeric to, required boolean comments) {
        var from = arguments.from;
        var to = arguments.to;
        var wrapped = 0;
        if (arguments.comments && !isObject(variables.comments)) {
            variables.comments = new Comments(variables.src);
        }
        while (to > from && wrapped++ < 20) {
            var open = arguments.comments ? variables.comments.skipBack(from) - 1 : skipBlanksBack(from);
            var close = arguments.comments ? variables.comments.skipForward(to) : skipBlanksForward(to);
            var pair = open >= 0 && close < variables.n ? mid(variables.src, open + 1, 1) & mid(variables.src, close + 1, 1) : "";
            if (pair != "()" && pair != "[]" && pair != "{}") {
                break;
            }
            from = open;
            to = close + 1;
        }
        return {"from": from, "to": to};
    }

    private numeric function skipBlanksBack(required numeric from) {
        var p = arguments.from - 1;
        while (p >= 0 && find(mid(variables.src, p + 1, 1), variables.BLANKS)) {
            p--;
        }
        return p;
    }

    /**
     * The offset of the first character at or after p that is neither a blank nor in a comment ( // to the end of the line, a block
     * comment, a tag comment, which can nest), or the length of the text. An unterminated comment runs to the end.
     */
    private numeric function skipTrivia(required numeric p) {
        var at = arguments.p;
        while (at < variables.n) {
            var end = commentEnd(at, variables.n);
            if (end >= 0) {
                at = end;
            } else if (find(mid(variables.src, at + 1, 1), variables.BLANKS)) {
                at++;
            } else {
                break;
            }
        }
        return at;
    }

    /** The offset just after the comment that starts at p in the text that ends at "end", -1 when none does (an unterminated one ends at "end"). */
    private numeric function commentEnd(required numeric p, required numeric end) {
        if (startsAt("//", arguments.p, arguments.end)) {
            // to the carriage return or line feed that ends the line
            var eol = arguments.p;
            while (eol < arguments.end && !find(mid(variables.src, eol + 1, 1), chr(13) & chr(10))) {
                eol++;
            }
            return eol;
        }
        if (startsAt("/*", arguments.p, arguments.end)) {
            var close = variables.src.indexOf("*/", arguments.p + 2);
            return close < 0 || close + 2 > arguments.end ? arguments.end : close + 2;
        }
        // the delimiters of a CFML comment are written in two parts: the parser of Lucee before 7 takes them in a script for a comment
        if (startsAt("<!" & "---", arguments.p, arguments.end)) {
            var depth = 1;
            var at = arguments.p + 5;
            while (depth > 0 && at < arguments.end) {
                if (startsAt("<!" & "---", at, arguments.end)) {
                    depth++;
                    at += 5;
                } else if (startsAt("--" & "->", at, arguments.end)) {
                    depth--;
                    at += 4;
                } else {
                    at++;
                }
            }
            return at;
        }
        return -1;
    }

    private boolean function startsAt(required string word, required numeric p, required numeric end) {
        return arguments.p + len(arguments.word) <= arguments.end && mid(variables.src, arguments.p + 1, len(arguments.word)) == arguments.word;
    }

    private numeric function skipBlanksForward(required numeric to) {
        var p = arguments.to;
        while (p < variables.n && find(mid(variables.src, p + 1, 1), variables.BLANKS)) {
            p++;
        }
        return p;
    }

    /** The text of a range of offsets. */
    string function text(required numeric from, required numeric to) {
        return mid(variables.src, arguments.from + 1, arguments.to - arguments.from);
    }

    /** {line, column, offset}: line and column 1-based, offset 0-based (UTF-16 units from the start of the text, a byte order mark not counted). */
    struct function position(required numeric offset) {
        if (!arrayLen(variables.starts)) {
            variables.starts = [0];
            // a carriage return alone ends a line too; replaced one for one, the offsets stay
            var ends = variables.src.replaceAll("\r(?!\n)", chr(10));
            var at = ends.indexOf(chr(10));
            while (at >= 0) {
                variables.starts.append(at + 1);
                at = ends.indexOf(chr(10), at + 1);
            }
        }
        // the last line that starts at or before the offset
        var low = 1;
        var high = arrayLen(variables.starts);
        while (low < high) {
            var mid = int((low + high + 1) / 2);
            if (variables.starts[mid] <= arguments.offset) {
                low = mid;
            } else {
                high = mid - 1;
            }
        }
        return {"line": low, "column": arguments.offset - variables.starts[low] + 1, "offset": arguments.offset};
    }

    /** The range from the start of a to the end of b (the whole of two parts that follow each other), or an empty struct when one is missing or they are not in order. */
    struct function join(required struct a, required struct b) {
        if (structIsEmpty(arguments.a) || structIsEmpty(arguments.b) || arguments.a.from.offset >= arguments.b.to.offset) {
            return {};
        }
        return {"from": arguments.a.from, "to": arguments.b.to};
    }

    /**
     * The range of the tested expression of a statement (if (...), while (...), switch (...), a for's test): the range the parser gives,
     * completed as a span is (so the brackets that belong to the expression and the comments inside it are in), except the brackets of the
     * statement itself: when what encloses it is the "(" after the keyword if, while or switch and its ")", they are left out, with the
     * blanks and comments just inside them. An empty struct when it cannot be closed.
     */
    struct function condition(required numeric from, required numeric to) {
        var range = complete(arguments.from, arguments.to);
        if (structIsEmpty(range)) {
            return {};
        }
        var start = range.from;
        var end = range.to;
        if (mid(variables.src, start + 1, 1) == "(" && mid(variables.src, end, 1) == ")") {
            if (!isObject(variables.comments)) {
                variables.comments = new Comments(variables.src);
            }
            if (keywordBefore(variables.comments.skipBack(start))) {
                start = skipTrivia(start + 1);
                end = variables.comments.skipBack(end - 1);
                if (end <= start || reason(start, end) != "") {
                    return {};
                }
            }
        }
        return {"from": position(start), "to": position(end)};
    }

    // whether the text before p (the end of the last token before a bracket) ends with the keyword of a statement that has a condition in brackets
    private boolean function keywordBefore(required numeric p) {
        for (var word in ["if", "while", "switch"]) {
            var begin = arguments.p - len(word);
            // not case-sensitive: IF, While
            if (begin >= 0 && compareNoCase(mid(variables.src, begin + 1, len(word)), word) == 0 && (begin == 0 || !reFind("[A-Za-z0-9_$]", mid(variables.src, begin, 1)))) {
                return true;
            }
        }
        return false;
    }

    /**
     * The range of the value of the attribute "name" of the tag that starts at tagStart (its "<"), between the quotes that delimit it
     * (they are the tag's, not the expression's), with the blanks inside them left out; the text is kept as written, a # too. An empty struct
     * when the attribute is not there, is not quoted, is not closed or is blank.
     */
    struct function attribute(required numeric tagStart, required string name) {
        if (arguments.tagStart < 0 || arguments.tagStart >= variables.n || mid(variables.src, arguments.tagStart + 1, 1) != "<") {
            return {};
        }
        var p = arguments.tagStart + 1;
        while (p < variables.n && reFind("[A-Za-z0-9_$:]", mid(variables.src, p + 1, 1))) {
            p++;
        }
        while (p < variables.n) {
            while (p < variables.n && find(mid(variables.src, p + 1, 1), variables.BLANKS)) {
                p++;
            }
            var c = p < variables.n ? mid(variables.src, p + 1, 1) : "";
            if (p >= variables.n || c == ">" || c == "/") {
                return {};
            }
            var nameStart = p;
            while (p < variables.n && reFind("[A-Za-z0-9_$:.\-]", mid(variables.src, p + 1, 1))) {
                p++;
            }
            if (p == nameStart) {
                return {};
            }
            var found = mid(variables.src, nameStart + 1, p - nameStart);
            while (p < variables.n && find(mid(variables.src, p + 1, 1), variables.BLANKS)) {
                p++;
            }
            if (p >= variables.n || mid(variables.src, p + 1, 1) != "=") {
                continue; // an attribute with no value
            }
            p++;
            while (p < variables.n && find(mid(variables.src, p + 1, 1), variables.BLANKS)) {
                p++;
            }
            if (p >= variables.n) {
                return {};
            }
            var valueStart = p;
            if (find(mid(variables.src, p + 1, 1), variables.QUOTES)) {
                var st = {"p": p, "stack": [], "quote": "", "bad": false, "first": -1, "last": -1};
                run(st, p + 1, true);
                if (st.bad || st.quote != "" || arrayLen(st.stack)) {
                    return {};
                }
                p = st.p;
                if (found == arguments.name) {
                    var from = valueStart + 1;
                    var to = p - 1;
                    while (from < to && find(mid(variables.src, from + 1, 1), variables.BLANKS)) {
                        from++;
                    }
                    while (to > from && find(mid(variables.src, to, 1), variables.BLANKS)) {
                        to--;
                    }
                    return to > from ? {"from": position(from), "to": position(to)} : {};
                }
            } else {
                while (p < variables.n && !find(mid(variables.src, p + 1, 1), variables.BLANKS) && mid(variables.src, p + 1, 1) != ">") {
                    p++;
                }
                if (found == arguments.name) {
                    return {};
                }
            }
        }
        return {};
    }

    /**
     * Whether a text is a complete expression: not blank, balanced brackets and quotes, and neither begins nor ends with an
     * operator, or a comment (a comment inside it is fine). The check of the provider, and the one a consumer can apply to the text under a span.
     *
     * @return "" when it is, otherwise the reason
     */
    string function conformance(required string text) {
        var t = trim(arguments.text);
        if (t == "") {
            return "blank";
        }
        if (t != arguments.text) {
            return "blank at an end";
        }
        return new Spans(t).reason(0, len(t));
    }

    /** conformance() of the part [from, to) of the source, without a copy of it: the parts of a long chain each hold the ones before them. */
    string function reason(required numeric from, required numeric to) {
        if (arguments.to <= arguments.from) {
            return conformance(mid(variables.src, arguments.from + 1, arguments.to - arguments.from));
        }
        var start = arguments.from;
        while (start < arguments.to && asc(mid(variables.src, start + 1, 1)) <= 32) {
            start++;
        }
        if (start == arguments.to) {
            return "blank";
        }
        if (start != arguments.from || asc(mid(variables.src, arguments.to, 1)) <= 32) {
            return "blank at an end";
        }
        var st = scan(arguments.from, false, arguments.to, arguments.to);
        if (st.bad || arrayLen(st.stack) || st.quote != "") {
            return "unbalanced";
        }
        if (st.last < 0) {
            return "blank";
        }
        if (st.first > arguments.from || st.last < arguments.to) {
            return "comment at an end";
        }
        // the patterns need only an end of the part: the longest word is shorter than this
        var head = mid(variables.src, arguments.from + 1, min(16, arguments.to - arguments.from));
        var begin = max(arguments.from, arguments.to - 16);
        var tail = mid(variables.src, begin + 1, arguments.to - begin);
        if (reFind("^[&|*/%<>=?:,.;+)\]}]", head) || reFind("[&|+\-*/%<>=?:,.;!]$", tail)) {
            return "operator";
        }
        var words = "and|or|xor|eqv|imp|mod|eq|neq|ne|gt|gte|ge|lt|lte|le|is|contains";
        if (reFindNoCase("^(" & words & ")\b", head) || reFindNoCase("\b(" & words & "|not)$", tail)) {
            return "operator";
        }
        return "";
    }

    // The state after reading from "from" to "stop" in the text that ends at "end". The states gone through are kept, so a later scan from the
    // same place goes on from the last one it can use instead of reading the text again. A state can be used for any end that is 5 characters
    // (the most a step looks at) or more past it: up to there nothing depends on where the text ends.
    private struct function scan(required numeric from, required boolean withLead, required numeric stop, required numeric end) {
        var key = arguments.from & (arguments.withLead ? "+" : "-");
        if (!structKeyExists(variables.scans, key)) {
            variables.scans[key] = [];
        }
        var kept = variables.scans[key];
        var limit = min(arguments.stop, arguments.end - 5);
        var low = 0;
        var high = arrayLen(kept);
        while (low < high) {
            var middle = int((low + high) / 2);
            if (kept[middle + 1].p <= limit) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        var st = {"p": arguments.from, "stack": [], "quote": "", "bad": false, "first": -1, "last": -1};
        if (low) {
            st = duplicate(kept[low]);
        } else if (arguments.withLead) {
            st["lead"] = [];
        }
        run(st, arguments.stop, false, arguments.end, kept);
        return st;
    }

    /**
     * Reads the characters from st.p up to stop (when untilClean is true: past it, until no bracket and no string is open), keeping
     * what is open in st (stack of the closers expected; "#" and the quote for an interpolation in a string). st.bad: a closer with no opener.
     */
    public void function run(required struct st, required numeric stop, required boolean untilClean, numeric end, array kept) {
        var hash = variables.HASH;
        var keep = structKeyExists(arguments, "kept") && !isNull(arguments.kept);
        var textEnd = structKeyExists(arguments, "end") && !isNull(arguments.end) ? arguments.end : variables.n;
        while (st.p < textEnd && !st.bad) {
            // a state every 256 characters, as long as few brackets are open (copying many would cost what it saves)
            if (keep && st.p + 5 <= textEnd && arrayLen(st.stack) <= 64 && (!structKeyExists(st, "lead") || arrayLen(st.lead) <= 64)
                    && st.p >= (arrayLen(arguments.kept) ? arguments.kept[arrayLen(arguments.kept)].p : 0) + 256) {
                arguments.kept.append(duplicate(st));
            }
            if (st.p >= arguments.stop && (!arguments.untilClean || (!arrayLen(st.stack) && st.quote == ""))) {
                break;
            }
            var c = mid(variables.src, st.p + 1, 1);
            if (st.quote == "") {
                var comment = commentEnd(st.p, textEnd);
                if (comment >= 0) {
                    // a comment: its brackets and quotes mean nothing, and it is not code
                    st.p = comment;
                    continue;
                }
            }
            if (!find(c, variables.BLANKS)) {
                if (!structKeyExists(st, "first") || st.first < 0) {
                    st.first = st.p;
                }
                st.last = st.p + 1;
            }
            if (st.quote != "") {
                if (c == st.quote) {
                    if (st.p + 1 < textEnd && mid(variables.src, st.p + 2, 1) == c) {
                        st.p++;
                    } else {
                        st.quote = "";
                    }
                } else if (c == hash) {
                    if (st.p + 1 < textEnd && mid(variables.src, st.p + 2, 1) == hash) {
                        st.p++;
                    } else {
                        st.stack.append(hash & st.quote);
                        st.quote = "";
                    }
                }
            } else if (find(c, variables.QUOTES)) {
                st.quote = c;
            } else if (c == "(") {
                st.stack.append(")");
            } else if (c == "[") {
                st.stack.append("]");
            } else if (c == "{") {
                st.stack.append("}");
            } else if (c == ")" || c == "]" || c == "}") {
                if (!arrayLen(st.stack) && structKeyExists(st, "lead")) {
                    // before the range starts: the caller looks for its opener
                    st.lead.append(c);
                } else if (!arrayLen(st.stack) || st.stack[arrayLen(st.stack)] != c) {
                    st.bad = true;
                } else {
                    arrayDeleteAt(st.stack, arrayLen(st.stack));
                }
            } else if (c == hash) {
                if (arrayLen(st.stack) && left(st.stack[arrayLen(st.stack)], 1) == hash) {
                    st.quote = mid(st.stack[arrayLen(st.stack)], 2, 1);
                    arrayDeleteAt(st.stack, arrayLen(st.stack));
                } else {
                    st.bad = true;
                }
            }
            st.p++;
        }
    }

}
