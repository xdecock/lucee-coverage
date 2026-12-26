component {
    processingdirective pageencoding="iso-8859-1";

    function f() {
        var a = "éééééééééééééééééééééééééééééé";
        var b = 2;
        if (b == 3) {
            b = 4;
        }
        return b;
    }

    function g(
        at = now()
    ) {
        return 1;
    }
}
