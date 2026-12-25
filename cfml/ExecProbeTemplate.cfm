<!---
    The template half of the execution probe (ExecQuirks.cfc / ExecQuirks.java), included once by ExecProbeSubject.cfc, and the example of the
    quirk constant-output-merged: inside cfoutput, the engine's parser makes ONE statement of consecutive literal text and constant expressions.
    The two constants below run, but only the first has a statement: the line of the second is neither covered nor uncovered. With blank strings
    there (a space between the quotes) the whole statement is whitespace, and no line of it is listed at all. The expression of the variable
    is the control: it has a statement of its own. The probe finds the lines by the text of the two constants and of the control; keep one a line.
--->
<cfset probeControl = "control">
<cfoutput>
#"fold-first"#
#"fold-next"#
#probeControl#
</cfoutput>
