component {
    // Left sides that only Lucee 7.1 and later compile (7.0 and earlier: "left operand of the Elvis operator has to be a variable or a function call").
    // Called as Elvis.cfc is.
    function id(x) { if (isNull(x)) { return; } return x; }
    function e01(a, b, c) { var x = (a ? b : c) ?: "d"; return x; }
    function e03(a, b, c) { var x = (id(b) ?: id(a ? b : c)) ?: "d"; return x; }
    function e04(a, b, c) { var x = (id(b) ?: (a && a)) ?: "d"; return x; }
    // Lucee drops the ?: (and its right side) after a boolean: only the operands are branches
    function e13(a, b, c) { var x = (a && a) ?: (a ? 1 : 2); return x; }
}
