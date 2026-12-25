<cfscript>
// Switches the automatic mode off (the page is a request of that mode itself, and ends with the response).
header name="Content-Type" value="text/plain";
server.pr.cov.perRequestAuto(false);
writeOutput("auto off");
</cfscript>
