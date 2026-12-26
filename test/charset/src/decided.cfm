<cfimport taglib="./tags" prefix="t">
<cfset ete = "éééééééééé">
<cfif len(ete) GT 0 AND ete NEQ "ñ">
<cfset b = 1>
<cfelseif ete EQ "é">
<cfset b = 2>
</cfif>
<cfset c = "éé"><cfif c EQ "é" OR len(c) LT 3><cfset d = "ü"></cfif>
<cfscript>
    e = "àà"; if (e == "à" || len(e) > 1) { f = "ö" & (len(e) > 1 ? "é" : "è"); }
    g = "ïïïïïïïï";
    switch (g) { case "ï": h = 1; break; default: h = "ë"; }
</cfscript>
<t:mark>
