<cfprocessingdirective pageencoding="iso-8859-1">
<cfset a = "éééééééééééééééééééé">
<cfif len(a) GT 1 AND a NEQ "é"><cfset b = "é"></cfif>
