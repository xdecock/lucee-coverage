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
}
