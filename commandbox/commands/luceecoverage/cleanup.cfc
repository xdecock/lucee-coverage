/**
 * Removes what the lucee-coverage module wrote into a server: the /luceecoverage mapping in the server's Lucee configuration and the
 * marker file (.luceecoverage-mapping) that says the mapping is the module's. Only those: a /luceecoverage mapping of your own
 * (one the marker does not describe) is never touched. The marker stays unless the mapping was removed or is confirmed not to be there. The server's config file is copied to <file>.bak-<UTC timestamp> first.
 * The agent itself leaves nothing behind: set luceecoverage.enable=false (or remove it) in server.json and restart.
 * Stop the server first: Lucee reads its configuration at startup.
 *
 * {code:bash}
 * luceecoverage cleanup
 * luceecoverage cleanup myserver
 * {code}
 *
 * @name.hint Name of the server (default: the server of the current directory)
 */
component {

	property name='serverService' inject='ServerService';

	function run( string name='' ) {
		var details = serverService.resolveServerDetails( len( arguments.name ) ? { name : arguments.name } : {} );
		if ( details.serverIsNew ) { return error( 'lucee-coverage: no server found' & ( len( arguments.name ) ? ' named [#arguments.name#]' : ' in this directory' ) ); }
		var serverInfo = details.serverInfo;
		var marker = serverInfo.customServerFolder & '/.luceecoverage-mapping';
		if ( !fileExists( marker ) ) {
			print.line( 'lucee-coverage: nothing to clean for server [#serverInfo.name#]: the module wrote no mapping (no #marker#).' );
			return;
		}
		var ours = trim( fileRead( marker ) );
		var removed = false;
		var absent = false; // the module's mapping is confirmed not to be in the server
		var why = '';
		if ( !findNoCase( 'lucee', serverInfo.cfengine ?: '' ) ) {
			why = 'the server is not a Lucee server now';
		} else if ( !len( ours ) ) {
			why = 'the marker is empty, so which mapping is the module''s is not known';
		} else {
			if ( !wirebox.getBinder().mappingExists( 'util@commandbox-cfconfig' ) || !wirebox.getBinder().mappingExists( 'CFConfigService@cfconfig-services' ) ) {
				return error( 'lucee-coverage: the commandbox-cfconfig module is not available: remove the /luceecoverage mapping (#ours#) from the server configuration yourself; the marker #marker# is kept.' );
			}
			var cfg = wirebox.getInstance( 'util@commandbox-cfconfig' ).resolveServerDetails( serverInfo.name, '', 'from' );
			var provider = wirebox.getInstance( 'CFConfigService@cfconfig-services' ).determineProvider( cfg.format, cfg.version );
			if ( len( cfg.path ) && !directoryExists( cfg.path ) ) {
				absent = true; // no server home: nothing holds a mapping
			} else if ( !provider.CFHomePathExists( cfg.path ) ) {
				why = 'no Lucee configuration was found in [#cfg.path#]';
			} else {
				absent = true;
				provider.read( cfg.path );
				var known = provider.getCFMappings() ?: {};
				for ( var key in listToArray( structKeyList( known ) ) ) {
					if ( reReplace( key, '/+$', '' ) != '/luceecoverage' ) { continue; }
					if ( ( known[ key ].physical ?: '' ) != ours ) {
						print.line( 'lucee-coverage: the [#key#] mapping (#known[ key ].physical ?: ''#) is not the one the module wrote (#ours#): left as it is.' );
						continue;
					}
					var files = wirebox.getInstance( 'ConfigBackup@commandbox-lucee-coverage' );
					var file = files.configFile( provider, cfg.path );
					var copy = files.backup( file );
					if ( files.removeMapping( file, '/luceecoverage', ours ) ) {
						removed = true;
						print.line( 'lucee-coverage: removed the [#key#] mapping (#ours#)' & ( len( copy ) ? '; the server config was copied to #copy# first' : '' ) );
						break;
					}
					absent = false;
					why = 'the [#key#] mapping could not be taken out of [#file#]';
				}
			}
		}
		if ( !removed && !absent ) {
			return error( 'lucee-coverage: the marker #marker# is kept: #why#. Remove the /luceecoverage mapping (#ours#) from the server configuration yourself, then delete the marker.' );
		}
		fileDelete( marker );
		print.line( 'lucee-coverage: removed #marker#' & ( removed ? '' : ' (no mapping of the module was in the server configuration)' ) );
	}

}
