<cfscript>
setting showdebugoutput=false;
w = url.w ?: "flat";
reps = val( url.reps ?: 7 );
record = ( url.record ?: "1" ) == "1";
rec = "";
if ( record ) {
    rec = createObject( "java", "io.github.xdecock.luceecoverage.Coverage" );
    // ?max=1 spends the budget at once: the cost of a statement the recorder has no room for.
    if ( structKeyExists( url, "max" ) ) { rec.setMaxEntries( val( url.max ) ); }
}
work = new Work();
times = [];
for ( r = 1; r <= reps; r++ ) {
    if ( record ) { rec.start(); }
    t0 = getTickCount();
    if ( w == "flat" ) {
        work.flat( 400000 );
    } else if ( w == "deep" ) {
        for ( k = 1; k <= 1500; k++ ) { work.deep( 150 ); }
    } else {
        work.runClosure( function( v ){ var q = v + 1; var s = q * 2; return s; }, 300000 );
    }
    times.append( getTickCount() - t0 );
    if ( record ) { rec.stop(); }
}
writeOutput( serializeJSON( { w: w, record: record, times: times, lucee: server.lucee.version } ) );
</cfscript>
