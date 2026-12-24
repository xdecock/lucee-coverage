<cfcomponent>
	<cffunction name="literal">
		<cfargument name="x" default="lit">
		<cfreturn x>
	</cffunction>
	<cffunction name="expression">
		<cfargument name="x" default="#now()#">
		<cfreturn isDate( x )>
	</cffunction>
	<cffunction name="never">
		<cfargument name="x" default="#createUUID()#" type="string">
		<cfreturn x>
	</cffunction>
	<cffunction name="multiLine">
		<cfargument
			name="a"
			required="false"
			default="multi"
		>
		<cfargument
			name="b"
			default="#1 + 1#"
		>
		<cfreturn a & b>
	</cffunction>
</cfcomponent>
