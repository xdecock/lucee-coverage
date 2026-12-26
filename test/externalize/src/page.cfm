<cfset a = 1>
<cfif a eq 1>
    <p>This line of HTML is well over ten characters: é 😀</p>
<cfelse>
    <p>This branch is skipped and is also long</p>
</cfif>
<cfif a eq 1>
    <cfset b = 2>
                    <cfset c = 3>
</cfif>
<cfoutput>
    <div class="a-long-attribute">#a#</div>
</cfoutput>
<cfif a eq 2>
    <!--- a comment before the text --->
    <div class="never-shown">never shown, never run</div>
</cfif>
#"not output: outside cfoutput, a line of text"#
<cfoutput>#"a long constant written through hashes"#</cfoutput>
