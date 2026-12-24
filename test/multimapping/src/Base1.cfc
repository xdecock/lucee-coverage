component {

    function greet(required string who) {
        var text = "hello " & arguments.who;
        return text;
    }

    function walk(required array items, required any callback) {
        for (var item in arguments.items) {
            arguments.callback(item);
        }
    }

    function never() {
        var unused = 1;
        return unused;
    }

}
