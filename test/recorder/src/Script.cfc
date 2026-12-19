component {
    pc = 1;
    function run(mode = 1) {
        var a = 1;
        var b = a
            + 2;
        var s = "multi
line";
        for (var i = 1; i <= 2; i++) {
            a += i;
        }
        while (a < 10) {
            a++;
        }
        do {
            a--;
        } while (a > 9);
        for (var k in {x: 1}) {
            a += 1;
        }
        switch (mode) {
            case 1:
                a = 1;
                break;
            case 2:
                a = 2;
                break;
            default:
                a = 3;
        }
        try {
            a = 1;
        } catch (any e) {
            a = 2;
        } finally {
            a = 3;
        }
        var t = a == 3 ? "y" : "n";
        var f = function(x) {
            return x * 2;
        };
        var l = (x) => x + 1;
        f(1);
        l(1);
        if (a == 0) {
            a = 10;
        } else if (a == 1) {
            a = 11;
        } else {
            a = 12;
        }
        lock name="n" timeout="5" {
            a = 4;
        }
        savecontent variable="v" {
            writeOutput("x");
        }
        transaction {
            a = 5;
        }
        thread name="th" {
            a = 6;
        }
        threadJoin("th");
        silent {
            a = 7;
        }
        loop from="1" to="2" index="j" {
            a = 8;
        }
        loop array="#[1]#" item="q" {
            a = 9;
        }
        var arr = [1, 2].map(function(v) {
            return v;
        });
        var st = {
            a: 1,
            b: 2
        };
        if (mode == 99) {
            never();
        }
        return a;
    }
    function never() {
        var z = 1;
        return z;
    }
}
