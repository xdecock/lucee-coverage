component {

    function greet(required string who) {
        var text = "hello " & arguments.who;
        if (len(text) > 100) {
            text = left(text, 100);
        }
        return text;
    }

    function never() {
        return 1;
    }

}
