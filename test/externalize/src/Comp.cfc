component output="true" {
    function show(n) {
        if (n > 0) {
            writeOutput("a long string in script is no text statement");
        }
    }
    function shape(n) output="true" {
        savecontent variable="local.out" {
            show(n);
        }
    }
}
