component {
    function alpha() {
        var x = 1;
        return x;
    }

    function beta() {
        var y = 2;
        return y;
    }

    function gamma( n ) {
        var s = 0;
        for ( var i = 1; i <= n; i++ ) {
            s += i;
        }
        return s;
    }

    function pick( flag ) {
        return flag ? "yes" : "no";
    }

    function never() {
        return 1;
    }
}
