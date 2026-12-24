<cfset a = 1><cfif a and b><cfset x = a ? 1 : 2><cfelseif a or c>x<cfelse>y</cfif>
<cfloop from="1" to="3" index="i"><cfif i eq 2 && a>z</cfif></cfloop>
<cfloop array="#arr#" item="it"><cfset q = it ?: 0></cfloop>
<cfloop collection="#st#" item="k"><cfif k is "a">1</cfif></cfloop>
<cfloop list="a,b" item="l">#l ? 1 : 2#</cfloop>
<cfloop condition="a and b"><cfbreak></cfloop>
<cfloop query="q"><cfif a>1</cfif></cfloop>
<cfswitch expression="#a#"><cfcase value="1"><cfset x = a ? 1 : 2></cfcase><cfdefaultcase>d</cfdefaultcase></cfswitch>
<cftry><cfset x = 1 ? 2 : 3><cfcatch type="any"><cfset y = a && b></cfcatch></cftry>
<cfscript>
  if (a) { b = a ? 1 : 2; } else if (c) { d = 1; }
  x = isNull(a) ? 1 : 2;
  z = a ?: b ?: c;
</cfscript>
<cffunction name="g"><cfargument name="a"><cfreturn a ? 1 : (b && c)></cffunction>
<cfset s = "multi
line" & (a ? "x" : "y") & (b
  && c)>
