component {
    function m1(a, b, c) {
        var x = a
            ? b
            : c;
        return x;
    }
    function m2(a, b) {
        return foo(
            a && b,
            a || b
        );
    }
    function foo(x, y) { return x && y; }
}
