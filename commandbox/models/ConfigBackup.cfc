/** A copy of a server's Lucee config file before this module rewrites it: <file>.bak-<UTC timestamp>. */
component {

	// injected when WireBox makes the component (the cleanup command); not needed for backup()
	property name='pretty' inject='JSONPrettyPrint@JSONPrettyPrint';

	/**
	 * The config file the cfconfig provider reads and writes for this server: .CFConfig.json (Lucee 6 and later) or lucee-server.xml (Lucee 5).
	 * Empty when there is none yet (nothing to lose then).
	 */
	string function configFile( required any provider, required string path ) {
		var candidates = [];
		provider.setCFHomePath( path );
		if ( structKeyExists( provider, 'calculateConfigFilePath' ) ) { candidates.append( provider.calculateConfigFilePath() ); }
		candidates.append( path & '/context/.CFConfig.json' );
		candidates.append( path & '/context/lucee-server.xml' );
		for ( var f in candidates ) {
			if ( len( f ) && fileExists( f ) ) { return f; }
		}
		return '';
	}

	/** Copies the file; returns the copy's path, or '' when there was no file. A name that is taken gets a counter: no backup is overwritten. */
	string function backup( required string file ) {
		if ( !len( file ) || !fileExists( file ) ) { return ''; }
		var stamp = dateTimeFormat( dateConvert( 'local2utc', now() ), 'yyyymmdd"T"HHnnss"Z"' );
		var copy = file & '.bak-' & stamp;
		var n = 1;
		while ( fileExists( copy ) ) { copy = file & '.bak-' & stamp & '-' & n; n++; }
		fileCopy( file, copy );
		return copy;
	}

	/** The backup of the config of the server at <path> (what configFile finds), '' when there is nothing to back up. */
	string function backupOf( required any provider, required string path ) {
		return backup( configFile( provider, path ) );
	}

	/** A .CFConfig.json without its comments. Strings are matched first and put back: "//" or a comment mark inside a value (a URL, a connection string) stays. */
	string function stripComments( required string json ) {
		return javaCast( 'string', arguments.json ).replaceAll( '("[^"\\]*+(?:\\.[^"\\]*+)*+")|//[^\r\n]*|/\*[\s\S]*?\*/', '$1' );
	}

	/**
	 * Removes the mapping <virtual> from the config file, only when its physical path is <physical> (the one this module wrote). The cfconfig providers
	 * merge into what is on disk, so a mapping cannot be removed through them. Lucee 6 and later: the "mappings" key of .CFConfig.json, rewritten the way the
	 * provider writes it; Lucee 5: the <mapping> element of lucee-server.xml. Returns whether something was removed. The caller has made the backup.
	 */
	boolean function removeMapping( required string file, required string virtual, required string physical ) {
		if ( !len( file ) || !fileExists( file ) ) { return false; }
		if ( right( file, 4 ) == '.xml' ) {
			var xml = fileRead( file );
			var pattern = '<mapping\b[^>]*\bvirtual="' & virtual & '/*"[^>]*/>';
			var found = reFindNoCase( pattern, xml, 1, true );
			while ( found.pos[ 1 ] > 0 ) {
				var element = mid( xml, found.pos[ 1 ], found.len[ 1 ] );
				if ( findNoCase( 'physical="' & physical & '"', element ) ) {
					fileWrite( file, left( xml, found.pos[ 1 ] - 1 ) & mid( xml, found.pos[ 1 ] + found.len[ 1 ], len( xml ) ) );
					return true;
				}
				found = reFindNoCase( pattern, xml, found.pos[ 1 ] + found.len[ 1 ], true );
			}
			return false;
		}
		var data = deserializeJSON( stripComments( fileRead( file ) ) );
		var removed = false;
		for ( var section in [ 'mappings', 'CFMappings' ] ) {
			if ( !structKeyExists( data, section ) || !isStruct( data[ section ] ) ) { continue; }
			for ( var key in listToArray( structKeyList( data[ section ] ) ) ) {
				if ( reReplace( key, '/+$', '' ) == virtual && ( data[ section ][ key ].physical ?: '' ) == physical ) {
					structDelete( data[ section ], key );
					removed = true;
				}
			}
		}
		if ( removed ) { fileWrite( file, pretty.formatJson( serializeJSON( data ) ) ); }
		return removed;
	}
}
