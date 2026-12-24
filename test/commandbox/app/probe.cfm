<cfscript>
// one JSON line: the JVM arguments, where /luceecoverage points, whether the recorder (the agent) is there, and what Coverage.cfc says through the mapping
root = getDirectoryFromPath( getCurrentTemplatePath() );
r = { args = createObject( "java", "java.lang.management.ManagementFactory" ).getRuntimeMXBean().getInputArguments().toString(), mapping = expandPath( "/luceecoverage" ) };
try {
	createObject( "java", "io.github.xdecock.luceecoverage.Coverage" ).captureId();
	r.recorder = "ok";
} catch ( any e ) {
	r.recorder = "absent";
}
try {
	cov = createObject( "component", "luceecoverage.Coverage" ).init( root = root, mapping = "/app", source = "src" );
	r.smoke = true;
	cov.begin();
	new app.Calc().sign( 3 );
	r.lines = cov.lines( root & "src/Calc.cfc" );
} catch ( any e ) {
	r.smoke = false;
	r.error = e.type & ": " & e.message;
}
writeOutput( serializeJSON( r ) );
</cfscript>
