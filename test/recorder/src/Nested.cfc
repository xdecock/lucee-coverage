component {
    function run() {
        var s1 = 1;
        ```
        <cfset i1 = 1>
        <cfscript>
            s2 = 1;
            ```
            <cfset i2 = 1>
            <cfscript>
                s3 = 1;
                if (s3 == 2) {
                    never3 = 1;
                }
            </cfscript>
            <cfset i2b = 1>
            ```
            s2b = 1;
        </cfscript>
        <cfset i1b = 1>
        ```
        var s1b = 1;
        return s1b;
    }
}
