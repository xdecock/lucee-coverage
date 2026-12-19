<cfcomponent>
    <cfproperty name="p" type="string" default="d">
    <cffunction name="run" access="public" returntype="numeric">
        <cfargument name="n" type="numeric" default="1">
        <cfset var a = n>
        <cfif a eq 1>
            <cfreturn 1>
        </cfif>
        <cfreturn 2>
    </cffunction>
    <cffunction name="never" access="public">
        <cfset var q = 1>
        <cfreturn q>
    </cffunction>
    <cfset init_code = 1>
</cfcomponent>
