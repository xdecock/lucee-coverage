package lucee.commons.lang;

/** The two methods of Lucee's StringUtil that ExpressionUtil.doLog calls (the second one on Lucee 7.1 and later), for the tests of the rewrite. */
public final class StringUtil {

    private StringUtil() {
    }

    public static int indexOfIgnoreCase(String haystack, String needle) {
        return haystack.toLowerCase().indexOf(needle.toLowerCase());
    }

    public static int indexOfIgnoreCaseNoCheck(String haystack, String needle) {
        return indexOfIgnoreCase(haystack, needle);
    }
}
