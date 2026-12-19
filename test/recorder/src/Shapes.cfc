component {
    function run(n) {
        var double = function(x) { return x * 2; };
        var items = [1, 2, 3].map(function(v) {
            return double(v);
        });
        savecontent variable="local.out" { include "/fixture/part.cfm"; }
        return items.len() + n;
    }
    function never() {
        return arrayMap([1], (v) => v + 1);
    }
}
