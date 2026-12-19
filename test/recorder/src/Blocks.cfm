<cfloop from="1" to="2" index="i">
    <cfset a = i>
</cfloop>
<cfif a eq 1>
    <cfset b1 = 1>
<cfelseif a eq 2>
    <cfset b2 = 1>
<cfelse>
    <cfset b3 = 1>
</cfif>
<cfswitch expression="#a#">
    <cfcase value="1">
        <cfset c1 = 1>
    </cfcase>
    <cfcase value="2">
        <cfset c2 = 1>
    </cfcase>
    <cfdefaultcase>
        <cfset c3 = 1>
    </cfdefaultcase>
</cfswitch>
<cftry>
    <cfset d1 = 1>
    <cfcatch type="any">
        <cfset d2 = 1>
    </cfcatch>
    <cffinally>
        <cfset d3 = 1>
    </cffinally>
</cftry>
<cfoutput>
    <cfset e1 = 1>
</cfoutput>
<cfsavecontent variable="f">
    <cfset f1 = 1>
</cfsavecontent>
<cflock name="x" timeout="5">
    <cfset g1 = 1>
</cflock>
<cfscript>
    function h() {
        return 1;
    }
</cfscript>
<cffunction name="k">
    <cfset k1 = 1>
    <cfreturn 1>
</cffunction>
<cfset k()>
