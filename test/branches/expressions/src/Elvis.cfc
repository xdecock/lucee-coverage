component {
    // The left side of ?: with jumps of its own. run.cfm calls each with the same seven sets of arguments: a is true 5 times and
    // false twice, b is true 4 times and not given 3 times, c is not given once (and then b is, and a is true).
    function id(x) { if (isNull(x)) { return; } return x; }
    // b, or nothing: reading a b that was not given throws on Lucee 7.0, and a left side that throws passes no null test
    function mb(s) { if (structKeyExists(s, "b")) { return s.b; } }
    function e02(a, b, c) { var x = mb(a ? arguments : {b: c}) ?: (a ? 1 : 2); return x; }
    function e05(a, b, c) { var x = id(b ?: a) ?: "d"; return x; }
    // a variable with a computed name is compiled where it stands
    function e06(a, b, c) { var s = {}; var x = s[mb(arguments) ?: "k"] ?: (a ? 1 : 2); return x; }
    function e07(a, b, c) { var s = {x: 1}; var x = s[a ? "x" : "y"] ?: (a && a ? 1 : 2); return x; }
    // the ?: whose left side is compiled in a method of its own: its jumps come after those that follow it in the source
    function e08(a, b, c) { var x = (mb(arguments) ?: "d") & (a ? 1 : 2); return x; }
    function e09(a, b, c) { var x = (mb(arguments) ?: "d") & (a && a) & (b ?: "e"); return x; }
    function e10(a, b, c) { try { return mb(arguments) ?: "d"; } catch (any e) { return 0; } }
    function e11(a, b, c) { if (mb(arguments) ?: false) { return 1; } return 2; }
    function e12(a, b, c) { var x = mb(arguments) ?: (id() ?: (a ? 1 : 2)); return x; }
}
