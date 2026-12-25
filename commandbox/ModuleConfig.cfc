/**
 * Starts a CommandBox Lucee server with the lucee-coverage Java agent, when asked to (opt-in).
 *
 * Interception point: onServerStart (serverInfo.JVMArgs, a string: appended to, never replaced).
 *
 * Settings, resolved in this order: server.json "luceecoverage": {...}  ->  global `server.defaults`
 * (box config set server.defaults.luceecoverage.enable=true)  ->  the settings below.
 */
component {

	// No this.dependencies on commandbox-cfconfig: a CommandBox without it would then refuse the whole module ("Cannot activate module").
	// The agent does not need it; only the /luceecoverage mapping does, and onServerInstall says so when it is missing.

	function configure() {
		settings = new models.Settings().defaults();
	}

	private struct function resolve( required struct interceptData ) {
		var serverInfo = interceptData.serverInfo;
		var serverJSON = interceptData.serverJSON ?: wirebox.getInstance( 'ServerService' ).readServerJSON( serverInfo.serverConfigFile ?: '' );
		var systemSettings = wirebox.getInstance( 'SystemSettings' );
		var defaults = wirebox.getInstance( 'ConfigService' ).getSetting( 'server.defaults', {} );
		systemSettings.expandDeepSystemSettings( defaults );
		systemSettings.expandDeepSystemSettings( serverJSON );
		var r = new models.Settings().resolve( serverJSON, defaults, settings );
		r.on = isBoolean( r.enable ) && r.enable && findNoCase( 'lucee', serverInfo.cfengine ?: ( interceptData.installDetails.engineName ?: '' ) ) > 0;
		r.home = r.installID.len() ? serverInfo.serverHomeDirectory & '/lucee-coverage' : modulePath & '/lib';
		return r;
	}

	/** The package that carries the jar and cfml/: from the module itself, or installed once into the server home. */
	private void function ensurePackage( required struct s ) {
		if ( !s.installID.len() ) { return; }
		var pkg = wirebox.getInstance( 'packageService' );
		if ( directoryExists( s.home ) && pkg.isPackage( s.home ) && s.installID == ( fileExists( s.home & '/.installID' ) ? fileRead( s.home & '/.installID' ) : '' ) ) { return; }
		pkg.installPackage( id=s.installID, directory=s.home, save=false, saveDev=false );
		fileWrite( s.home & '/.installID', s.installID );
	}

	/**
	 * The /luceecoverage mapping (lib/cfml: Coverage.cfc and what it uses), put into the server's own Lucee configuration, so that
	 * new luceecoverage.Coverage() works with nothing in Application.cfc. Done with the provider API of the cfconfig module (bundled with CommandBox). Order does not matter: an import of the user's .cfconfig.json merges its CFMappings key by key, so the user's own /luceecoverage would win.
	 * A mapping the user already has under that name is never touched.
	 */
	function onServerInstall( required struct interceptData ) {
		var serverInfo = interceptData.serverInfo;
		var s = resolve( interceptData );
		if ( !s.on || !isBoolean( s.cfmlMapping ) || !s.cfmlMapping ) { return; }
		ensurePackage( s );
		var physical = s.home & '/cfml';
		if ( !wirebox.getBinder().mappingExists( 'util@commandbox-cfconfig' ) || !wirebox.getBinder().mappingExists( 'CFConfigService@cfconfig-services' ) ) {
			say( 'lucee-coverage: the commandbox-cfconfig module is not available, so /luceecoverage is not mapped (the agent is not affected). Map it yourself: /luceecoverage -> #physical#, or set luceecoverage.cfmlMapping=false to silence this.' );
			return;
		}
		var util = wirebox.getInstance( 'util@commandbox-cfconfig' );
		var details = util.resolveServerDetails( serverInfo.name, '', 'from' );
		var provider = wirebox.getInstance( 'CFConfigService@cfconfig-services' ).determineProvider( details.format, details.version );
		// what this module wrote last time (the server home survives an upgrade or a move of the module): that mapping is ours to update, any other is the user's
		var marker = serverInfo.customServerFolder & '/.luceecoverage-mapping';
		var ours = fileExists( marker ) ? trim( fileRead( marker ) ) : '';
		if ( provider.CFHomePathExists( details.path ) ) {
			provider.read( details.path );
			var known = provider.getCFMappings() ?: {};
			for ( var key in listToArray( structKeyList( known ) ) ) {
				if ( reReplace( key, '/+$', '' ) != '/luceecoverage' ) { continue; }
				var current = known[ key ].physical ?: '';
				if ( current == physical ) { return; }
				if ( !len( ours ) || current != ours ) {
					say( 'lucee-coverage: the server already has a [#key#] mapping (#current#), left as it is.' );
					return;
				}
				known.delete( key );
				provider.setCFMappings( known );
			}
		}
		// the server's config file is copied (<file>.bak-<UTC timestamp>) before the provider rewrites it
		var copy = new models.ConfigBackup().backupOf( provider, details.path );
		provider.addCFMapping( virtual='/luceecoverage', physical=physical, archive='', primary='physical', inspectTemplate='once' ).write( details.path );
		fileWrite( marker, physical );
		say( 'lucee-coverage: mapped /luceecoverage to #physical#' & ( len( copy ) ? ' (the server config was copied to #copy# first)' : '' ) & '. DEVELOPMENT TOOL, not for a production server; `box luceecoverage cleanup` removes the mapping.' );
	}

	function onServerStart( required struct interceptData ) {
		var serverInfo = interceptData.serverInfo;
		var s = resolve( interceptData );
		if ( !isBoolean( s.enable ) || !s.enable ) { return; }
		if ( !s.on ) {
			say( 'lucee-coverage: server [#serverInfo.name#] is not a Lucee server, agent not added.' );
			return;
		}
		ensurePackage( s );
		var jar = s.home & '/lucee-coverage-agent.jar';
		if ( !fileExists( jar ) ) {
			// a versioned file name (lucee-coverage-agent-<sha>.jar): take the only jar
			var jars = directoryList( s.home, true, 'path', '*.jar' );
			if ( jars.len() != 1 ) { throw( type='lucee-coverage', message='No single lucee-coverage agent jar in [#s.home#]' ); }
			jar = jars[ 1 ];
		}
		// the values end up inside one double-quoted JVM argument: a quote, a line break or a NUL would end it and add arguments of the caller's choosing
		new models.Settings().validate( s );
		var opts = [];
		if ( isBoolean( s.expressions ) && s.expressions ) { opts.append( 'expressions' ); }
		if ( len( s.include ) ) { opts.append( 'include=' & s.include ); }
		if ( len( s.exclude ) ) { opts.append( 'exclude=' & s.exclude ); }
		if ( len( s.options ) ) { opts.append( s.options ); }
		var arg = '-javaagent:' & jar & ( opts.len() ? '=' & opts.toList() : '' );
		// APPEND: server.json jvm.args / jvmArgs are already in serverInfo.JVMArgs at this point
		serverInfo.JVMArgs = ( serverInfo.JVMArgs ?: '' ) & ' "' & replace( arg, '\', '\\', 'all' ) & '"';
		say( 'lucee-coverage: added #arg# (DEVELOPMENT TOOL, not for a production server: it records every executed line)' );
	}

	private function say( message ) {
		if ( wirebox.getBinder().mappingExists( 'interactiveJob' ) ) {
			wirebox.getInstance( 'interactiveJob' ).addLog( message );
		} else {
			wirebox.getInstance( 'logbox:logger:console' ).info( message );
		}
	}

}
