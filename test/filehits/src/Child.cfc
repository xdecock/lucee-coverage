component extends="Base" {

    function run() {
        var seen = [];
        walk([1, 2], function(i) { seen.append(i); });
        var twice = seen.map(function(i) { return i * 2; });
        return greet("child") & arrayLen(seen) & arrayLen(twice);
    }

}
