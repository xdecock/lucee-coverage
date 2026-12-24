component extends="viaA.Base3" {

    function run() {
        var seen = [];
        walk([1, 2], function(i) { seen.append(i); });
        return greet("child") & arrayLen(seen);
    }

}
