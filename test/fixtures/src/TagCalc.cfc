<cfcomponent>
    <cffunction name="sign" returntype="numeric">
        <cfargument name="n" type="numeric">
        <cfif n gt 0>
            <cfreturn 1>
        </cfif>
        <cfreturn 0>
    </cffunction>
</cfcomponent>
