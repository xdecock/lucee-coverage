component {
    // Left sides that throw, give null or give a value, as the argument says. Lucee 6.0 and later takes the right side for what is thrown;
    // Lucee 5 throws it on, so there the call is in neither arm. record.cfm calls t01 to t08 with the same seven calls: 4 throw, 2 null, 1 value.
    function lv(m) { if (m == "throw") { throw(message = "lv"); } if (m == "value") { return "v"; } }
    function t01(m, n) { var x = lv(m) ?: "d"; return x; }
    function t02(m, n) { var x = lv(m) ?: (lv(n) ?: "d"); return x; }
    function t03(m, n) { var x = (lv(m) ?: "d") & (lv(n) ?: "e"); return x; }
    function t04(m, n) {
        var x = "";
        try {
            x = lv(m) ?: "d";
        } finally {
            x = x & "f";
        }
        return x;
    }
    function t05(m, n) {
        try {
            return lv(m) ?: "d";
        } catch (any e) {
            return 0;
        }
    }
    // the page's own try and catch around the same call is no arm
    function t06(m, n) {
        var x = 0;
        try {
            x = lv(m);
        } catch (any e) {
            x = 1;
        }
        var y = x ?: "d";
        return y;
    }
    function t07(m, n) { if (lv(m) ?: false) { return 1; } return 2; }
    function t08(m, n) {
        try {
            var x = 1;
        } finally {
            var y = lv(m) ?: "d";
        }
        return y;
    }
}
