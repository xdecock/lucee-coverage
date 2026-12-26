component {
    function run() {
        var x = 1;
        ```
        <cfset y = 2>
        <cfif x eq 1>
            <cfset z = 3>
        </cfif>
        ```
        var after = 4;
        return y;
    }
    function never() {
        var q = 1;
        ```
        <cfset w = 5>
        ```
        return q;
    }
    function later() {
        var a = 1;
        ```
        <cfset b = 2>
        ```
        // a comment
        ```
        <p>later</p>
        ```
        return a;
    }
}
