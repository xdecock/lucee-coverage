<cfset total = 0>
<cfloop from="1" to="3" index="i">
    <cfset total += i>
</cfloop>
<cfif total gt 100>
    <cfset big = true>
</cfif>
