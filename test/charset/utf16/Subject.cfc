component {
    function f(a, b) {
        var x = a and b;
        var y = a or b;
        var z = a && b;
        var w = a || b;
        return x;
    }

    function g(
        at = now()
    ) {
        return 1;
    }
}
