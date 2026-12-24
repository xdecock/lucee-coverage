package io.github.xdecock.luceecoverage.analysis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Where the parts of a decision are in the source: a port of cfml/Spans.cfc, which stays the reference. A range the parser gives is
 * completed from the text (a member access, a call, a bracket group that is still open) and trimmed; one that cannot be closed is not
 * given, never a shorter one. Offsets are 0-based UTF-16 units, a range is [from, to); a position is a 1-based line and column.
 */
public final class Spans {

    /** A position: 1-based line and column, and the 0-based offset (UTF-16 units from the start of the text, a byte order mark not counted). */
    public static final class Position {
        public final int line;
        public final int column;
        public final int offset;

        Position(int line, int column, int offset) {
            this.line = line;
            this.column = column;
            this.offset = offset;
        }

        boolean before(Position other) {
            return line < other.line || (line == other.line && column < other.column);
        }
    }

    /** A closed range, as positions. */
    public static final class Span {
        public final Position from;
        public final Position to;

        Span(Position from, Position to) {
            this.from = from;
            this.to = to;
        }
    }

    /** What is open while reading: the closers expected, the quote of a string, and whether a closer had no opener. */
    static final class State {
        int p;
        final List<String> stack = new ArrayList<>();
        String quote = "";
        boolean bad;
        /** Offset of the first and the end of the last character that is neither a blank nor in a comment; -1 before there is one. */
        int first = -1;
        int last = -1;
        /** The closers met before the range starts (the parser can start inside a literal); null when that is not allowed. */
        final List<Character> lead;

        State(int p, boolean withLead) {
            this.p = p;
            this.lead = withLead ? new ArrayList<>() : null;
        }

        State copy() {
            State c = new State(p, lead != null);
            c.stack.addAll(stack);
            c.quote = quote;
            c.bad = bad;
            c.first = first;
            c.last = last;
            if (lead != null) {
                c.lead.addAll(lead);
            }
            return c;
        }
    }

    private static final String BLANKS = " \t\n\r\f";
    private static final Pattern START_OPERATOR = Pattern.compile("^[&|*/%<>=?:,.;+)\\]}]");
    private static final Pattern END_OPERATOR = Pattern.compile("[&|+\\-*/%<>=?:,.;!]$");
    private static final String WORDS = "and|or|xor|eqv|imp|mod|eq|neq|ne|gt|gte|ge|lt|lte|le|is|contains";
    private static final Pattern START_WORD = Pattern.compile("^(" + WORDS + ")\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern END_WORD = Pattern.compile("\\b(" + WORDS + "|not)$", Pattern.CASE_INSENSITIVE);

    /** How far apart the states of a scan are kept, see {@link #scan}. */
    private static final int STRIDE = 256;
    /** The most open brackets a kept state has: more would cost as much as it saves. */
    private static final int MAX_KEPT_DEPTH = 64;
    /** The most characters one step of a scan looks at (the opening of a tag comment). */
    private static final int LOOKAHEAD = 5;

    private final String src;
    private final int n;
    private final Comments comments;
    private int[] starts;
    /** Where a scan started (times 2, plus 1 with a lead) -> the states it went through, in order. */
    private final Map<Integer, List<State>> scans = new HashMap<>();

    public Spans(String source) {
        this.src = source;
        this.n = source.length();
        this.comments = new Comments(source);
    }

    private char at(int i) {
        return src.charAt(i);
    }

    private boolean blank(int i) {
        return BLANKS.indexOf(at(i)) >= 0;
    }

    private static boolean isQuote(char c) {
        return c == '"' || c == '\'';
    }

    /** The completed and trimmed range of the part the parser put at [from, to), or null when it cannot be closed. */
    public Span close(int from, int to) {
        int[] range = complete(from, to);
        return range == null ? null : new Span(position(range[0]), position(range[1]));
    }

    /** The range as offsets {from, to}, or null. */
    int[] complete(int fromIn, int toIn) {
        if (fromIn < 0 || toIn <= fromIn || toIn > n) {
            return null;
        }
        State st = scan(fromIn, true, toIn, n);
        if (st.bad) {
            return null;
        }
        int from = fromIn;
        for (char closer : st.lead) {
            int before = skipBlanksBack(from);
            char opener = closer == ')' ? '(' : (closer == ']' ? '[' : '{');
            if (before < 0 || at(before) != opener) {
                return null;
            }
            from = before;
        }
        int guard = 0;
        while (guard++ < 1000) {
            run(st, st.p, true);
            if (st.bad) {
                return null;
            }
            // blanks and comments: what the parser's end can run over (Lucee 8.0 ends a node after the comment of its line)
            int q = skipTrivia(st.p);
            if (q >= n) {
                break;
            }
            char c = at(q);
            if (q == st.p && (c == '(' || c == '[')) {
                run(st, st.p + 1, false);
                continue;
            }
            int dot = c == '.' ? q : (c == '?' && q + 1 < n && at(q + 1) == '.' ? q + 1 : -1);
            // Lucee 7.1 ends a static access (a::b, a.b::c) right after the "::" (and the blanks after it): the name is still to come
            int colons = skipBlanksBack(st.p);
            if (colons >= 1 && at(colons) == ':' && at(colons - 1) == ':') {
                dot = colons;
            }
            // a chain can be broken after the dot: the name is on the next line
            int name = dot < 0 ? 0 : skipTrivia(dot + 1);
            if (dot < 0 || name >= n || !isNameStart(at(name))) {
                break;
            }
            st.p = name;
            while (st.p < n && isNamePart(at(st.p))) {
                st.p++;
            }
            st.last = st.p;
        }
        // A range ends with its last token and starts with its first: never on a blank or a comment (one inside it is part of it).
        // The end the parser gives can be past a comment (Lucee 8.0: a trailing // comment, a /* */ after the operand).
        int to = st.last >= 0 && st.last < st.p ? st.last : st.p;
        from = skipTrivia(from);
        while (to > from && blank(to - 1)) {
            to--;
        }
        // The brackets that enclose the part, with blanks and comments between them and it, are its own. When that makes a part that does
        // not conform (a quote in a comment), only the blanks are skipped.
        int[] range = enclose(from, to, true);
        if (!reason(range[0], range[1]).isEmpty()) {
            range = enclose(from, to, false);
        }
        from = range[0];
        to = range[1];
        // "#a#" is the variable a for the parser: the part is the whole string
        if (from > 0 && to < n && at(from - 1) == '#' && at(to) == '#') {
            if (from <= 1) {
                return null;
            }
            char quote = at(from - 2);
            if (!isQuote(quote) || to + 1 >= n || at(to + 1) != quote) {
                return null;
            }
            from -= 2;
            to += 2;
        }
        if (to <= from || !reason(from, to).isEmpty()) {
            return null;
        }
        return new int[] {from, to};
    }

    private static boolean isNameStart(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || c == '_' || c == '$';
    }

    private static boolean isNamePart(char c) {
        return isNameStart(c) || (c >= '0' && c <= '9');
    }

    // the range with the brackets around it taken in: a part always has an operator of its decision on one side at least, so a part with an
    // opening bracket before it and its closing one after it has them as its own (the parser leaves out the ones of a literal or of a group)
    private int[] enclose(int fromIn, int toIn, boolean skipComments) {
        int from = fromIn;
        int to = toIn;
        int wrapped = 0;
        while (to > from && wrapped++ < 20) {
            int open = skipComments ? comments.skipBack(from) - 1 : skipBlanksBack(from);
            int close = skipComments ? Comments.skipForward(src, to) : skipBlanksForward(to);
            if (open < 0 || close >= n) {
                break;
            }
            char o = at(open);
            char c = at(close);
            if (!((o == '(' && c == ')') || (o == '[' && c == ']') || (o == '{' && c == '}'))) {
                break;
            }
            from = open;
            to = close + 1;
        }
        return new int[] {from, to};
    }

    private int skipBlanksBack(int from) {
        int p = from - 1;
        while (p >= 0 && blank(p)) {
            p--;
        }
        return p;
    }

    /**
     * The offset of the first character at or after p that is neither a blank nor in a comment (// to the end of the line, a block
     * comment, a tag comment, which can nest), or the length of the text. An unterminated comment runs to the end.
     */
    private int skipTrivia(int p) {
        int at = p;
        while (at < n) {
            int end = commentEnd(at, n);
            if (end >= 0) {
                at = end;
            } else if (blank(at)) {
                at++;
            } else {
                break;
            }
        }
        return at;
    }

    /** The offset just after the comment that starts at p in the text that ends at {@code end}, -1 when none does (an unterminated one ends at {@code end}). */
    private int commentEnd(int p, int end) {
        if (starts("//", p, end)) {
            int eol = src.indexOf('\n', p);
            return eol < 0 || eol > end ? end : eol;
        }
        if (starts("/*", p, end)) {
            int close = src.indexOf("*/", p + 2);
            return close < 0 || close + 2 > end ? end : close + 2;
        }
        if (starts("<!---", p, end)) {
            int depth = 1;
            int at = p + 5;
            while (depth > 0 && at < end) {
                if (starts("<!---", at, end)) {
                    depth++;
                    at += 5;
                } else if (starts("--->", at, end)) {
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

    private boolean starts(String word, int p, int end) {
        return p + word.length() <= end && src.startsWith(word, p);
    }

    private int skipBlanksForward(int to) {
        int p = to;
        while (p < n && blank(p)) {
            p++;
        }
        return p;
    }

    /** {line, column} (both 1-based) of an offset. */
    Position position(int offset) {
        if (starts == null) {
            List<Integer> found = new ArrayList<>();
            found.add(0);
            for (int i = src.indexOf('\n'); i >= 0; i = src.indexOf('\n', i + 1)) {
                found.add(i + 1);
            }
            starts = new int[found.size()];
            for (int i = 0; i < starts.length; i++) {
                starts[i] = found.get(i);
            }
        }
        int low = 1;
        int high = starts.length;
        while (low < high) {
            int mid = (low + high + 1) / 2;
            if (starts[mid - 1] <= offset) {
                low = mid;
            } else {
                high = mid - 1;
            }
        }
        return new Position(low, offset - starts[low - 1] + 1, offset);
    }

    /** A position as the API gives it: line, column and offset. */
    static java.util.Map<String, Object> toMap(Position p) {
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("line", p.line);
        m.put("column", p.column);
        m.put("offset", p.offset);
        return m;
    }

    /** A range as the API gives it: {from, to}. */
    static java.util.Map<String, Object> toMap(Span span) {
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("from", toMap(span.from));
        m.put("to", toMap(span.to));
        return m;
    }

    /** The range from the start of {@code a} to the end of {@code b} (the whole of two parts that follow each other), or null when one is missing or they are not in order. */
    static Span join(Span a, Span b) {
        return a == null || b == null || !a.from.before(b.to) ? null : new Span(a.from, b.to);
    }

    /**
     * The range of the tested expression of a statement ({@code if (...)}, {@code while (...)}, {@code switch (...)}, a for's test): the
     * range the parser gives, completed as a span is (so the brackets that belong to the expression and the comments inside it are in),
     * except the brackets of the statement itself: when what encloses it is the {@code (} after the keyword {@code if}, {@code while} or
     * {@code switch} and its {@code )}, they are left out, with the blanks and comments just inside them. Null when it cannot be closed.
     */
    Span condition(int from, int to) {
        int[] range = complete(from, to);
        if (range == null) {
            return null;
        }
        int start = range[0];
        int end = range[1];
        if (at(start) == '(' && at(end - 1) == ')' && keywordBefore(comments.skipBack(start))) {
            start = skipTrivia(start + 1);
            end = comments.skipBack(end - 1);
            if (end <= start || !reason(start, end).isEmpty()) {
                return null;
            }
        }
        return new Span(position(start), position(end));
    }

    // whether the text before p (the end of the last token before a bracket) ends with the keyword of a statement that has a condition in brackets
    private boolean keywordBefore(int p) {
        for (String word : new String[] {"if", "while", "switch"}) {
            int begin = p - word.length();
            if (begin >= 0 && src.regionMatches(true, begin, word, 0, word.length()) && (begin == 0 || !isNamePart(at(begin - 1)))) {
                return true;
            }
        }
        return false;
    }

    /**
     * The range of the value of the attribute {@code name} of the tag that starts at {@code tagStart} (its {@code <}), between the quotes
     * that delimit it (they are the tag's, not the expression's), with the blanks inside them left out; the text is kept as written, a
     * {@code #} too. Null when the attribute is not there, is not quoted, is not closed or is blank.
     */
    Span attribute(int tagStart, String name) {
        if (tagStart < 0 || tagStart >= n || at(tagStart) != '<') {
            return null;
        }
        int p = tagStart + 1;
        while (p < n && (isNamePart(at(p)) || at(p) == ':')) {
            p++;
        }
        while (p < n) {
            while (p < n && blank(p)) {
                p++;
            }
            if (p >= n || at(p) == '>' || at(p) == '/') {
                return null;
            }
            int nameStart = p;
            while (p < n && (isNamePart(at(p)) || at(p) == '-' || at(p) == '.' || at(p) == ':')) {
                p++;
            }
            if (p == nameStart) {
                return null;
            }
            String found = src.substring(nameStart, p);
            while (p < n && blank(p)) {
                p++;
            }
            if (p >= n || at(p) != '=') {
                continue; // an attribute with no value
            }
            p++;
            while (p < n && blank(p)) {
                p++;
            }
            if (p >= n) {
                return null;
            }
            int valueStart = p;
            if (isQuote(at(p))) {
                State st = new State(p, false);
                run(st, p + 1, true);
                if (st.bad || !st.quote.isEmpty() || !st.stack.isEmpty()) {
                    return null;
                }
                p = st.p;
                if (found.equalsIgnoreCase(name)) {
                    int from = valueStart + 1;
                    int to = p - 1;
                    while (from < to && blank(from)) {
                        from++;
                    }
                    while (to > from && blank(to - 1)) {
                        to--;
                    }
                    return to > from ? new Span(position(from), position(to)) : null;
                }
            } else {
                while (p < n && !blank(p) && at(p) != '>') {
                    p++;
                }
                if (found.equalsIgnoreCase(name)) {
                    return null;
                }
            }
        }
        return null;
    }

    /** Whether a text is a complete expression: "" when it is, otherwise the reason. */
    static String conformance(String text) {
        return new Spans(text).reason(0, text.length());
    }

    /** {@link #conformance} of the part [from, to) of the source, without a copy of it: the parts of a long chain each hold the ones before them. */
    private String reason(int from, int to) {
        if (from > to) {
            src.substring(from, to); // a part that is all comment: fails as taking its text does
        }
        int start = from;
        while (start < to && at(start) <= ' ') {
            start++;
        }
        if (start == to) {
            return "blank";
        }
        if (start != from || at(to - 1) <= ' ') {
            return "blank at an end";
        }
        State st = scan(from, false, to, to);
        if (st.bad || !st.stack.isEmpty() || !st.quote.isEmpty()) {
            return "unbalanced";
        }
        if (st.last < 0) {
            return "blank";
        }
        if (st.first > from || st.last < to) {
            return "comment at an end";
        }
        // the end patterns need only the tail: the longest word is shorter than this
        int tail = Math.max(from, to - 16);
        if (START_OPERATOR.matcher(src).region(from, to).lookingAt() || END_OPERATOR.matcher(src).region(tail, to).find()) {
            return "operator";
        }
        // transparent bounds (the word boundary at the start of the tail sees what is before it) only inside the part
        if (START_WORD.matcher(src).region(from, to).lookingAt() || END_WORD.matcher(src).region(tail, to).useTransparentBounds(tail > from).find()) {
            return "operator";
        }
        return "";
    }

    /**
     * The state after reading from {@code from} to {@code stop} in the text that ends at {@code end}. The states gone through are kept, so a later
     * scan from the same place goes on from the last one it can use instead of reading the text again. A state can be used for any end that is
     * {@link #LOOKAHEAD} characters or more past it: up to there nothing depends on where the text ends.
     */
    private State scan(int from, boolean withLead, int stop, int end) {
        List<State> kept = scans.computeIfAbsent(from * 2 + (withLead ? 1 : 0), k -> new ArrayList<>());
        int limit = Math.min(stop, end - LOOKAHEAD);
        int low = 0;
        int high = kept.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (kept.get(mid).p <= limit) {
                low = mid + 1;
            } else {
                high = mid;
            }
        }
        State st = low == 0 ? new State(from, withLead) : kept.get(low - 1).copy();
        run(st, stop, false, end, kept);
        return st;
    }

    /**
     * Reads the characters from st.p up to {@code stop} (when {@code untilClean}: past it, until no bracket and no string is open),
     * keeping what is open in the state.
     */
    void run(State st, int stop, boolean untilClean) {
        run(st, stop, untilClean, n, null);
    }

    private void run(State st, int stop, boolean untilClean, int end, List<State> kept) {
        while (st.p < end && !st.bad) {
            if (kept != null && st.p + LOOKAHEAD <= end && st.stack.size() <= MAX_KEPT_DEPTH && (st.lead == null || st.lead.size() <= MAX_KEPT_DEPTH)
                && st.p >= (kept.isEmpty() ? STRIDE : kept.get(kept.size() - 1).p + STRIDE)) {
                kept.add(st.copy());
            }
            if (st.p >= stop && (!untilClean || (st.stack.isEmpty() && st.quote.isEmpty()))) {
                break;
            }
            char c = at(st.p);
            if (st.quote.isEmpty()) {
                int comment = commentEnd(st.p, end);
                if (comment >= 0) {
                    // a comment: its brackets and quotes mean nothing, and it is not code
                    st.p = comment;
                    continue;
                }
            }
            if (!blank(st.p)) {
                if (st.first < 0) {
                    st.first = st.p;
                }
                st.last = st.p + 1;
            }
            if (!st.quote.isEmpty()) {
                char q = st.quote.charAt(0);
                if (c == q) {
                    if (st.p + 1 < end && at(st.p + 1) == c) {
                        st.p++;
                    } else {
                        st.quote = "";
                    }
                } else if (c == '#') {
                    if (st.p + 1 < end && at(st.p + 1) == '#') {
                        st.p++;
                    } else {
                        st.stack.add("#" + st.quote);
                        st.quote = "";
                    }
                }
            } else if (isQuote(c)) {
                st.quote = String.valueOf(c);
            } else if (c == '(') {
                st.stack.add(")");
            } else if (c == '[') {
                st.stack.add("]");
            } else if (c == '{') {
                st.stack.add("}");
            } else if (c == ')' || c == ']' || c == '}') {
                if (st.stack.isEmpty() && st.lead != null) {
                    st.lead.add(c);
                } else if (st.stack.isEmpty() || !st.stack.get(st.stack.size() - 1).equals(String.valueOf(c))) {
                    st.bad = true;
                } else {
                    st.stack.remove(st.stack.size() - 1);
                }
            } else if (c == '#') {
                if (!st.stack.isEmpty() && st.stack.get(st.stack.size() - 1).charAt(0) == '#') {
                    st.quote = st.stack.get(st.stack.size() - 1).substring(1, 2);
                    st.stack.remove(st.stack.size() - 1);
                } else {
                    st.bad = true;
                }
            }
            st.p++;
        }
    }
}
