<cfscript>
// Run by internalRequest from inside an explicit request (check-explicit.cfm): a page context and a log of their own, on the same thread.
new app.Work().pick(true);
</cfscript>
