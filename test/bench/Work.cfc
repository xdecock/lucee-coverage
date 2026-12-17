component {
    numeric function flat( required numeric n ) {
        var x = 0;
        var y = 0;
        var z = 0;
        for ( var i = 1; i <= n; i++ ) {
            x = i * 2;
            y = x + 1;
            z = y mod 7;
        }
        return z;
    }
    numeric function deep( required numeric depth ) {
        if ( depth <= 0 ) {
            return 0;
        }
        var a = depth * 2;
        var b = a + 1;
        return b - a + deep( depth - 1 );
    }
    numeric function runClosure( required function fn, required numeric n ) {
        var t = 0;
        for ( var i = 1; i <= n; i++ ) {
            t += fn( i );
        }
        return t;
    }
}
