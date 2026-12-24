/** The defaults, and the resolution order used by ModuleConfig (onServerStart). */
component {
	function defaults() {
		return {
			// OPT-IN: nothing happens unless this is true
			'enable'      = false,
			// count and / or / ternary / elvis jumps too (agent option "expressions")
			'expressions' = true,
			// absolute folders, ";" separated: only these are instrumented (agent option "include") / left out
			'include'     = '',
			'exclude'     = '',
			// extra agent options, appended as is, e.g. "pseudoconstructor=off"
			'options'     = '',
			// empty: use the jar and cfml/ this module carries (lib/). Else a package id installed into
			// <server home>/lucee-coverage/ (ForgeBox "lucee-coverage@1.2.3", a folder, a zip, a url)
			'installID'   = '',
			// map /luceecoverage to cfml/ in the server's Lucee configuration (needs the cfconfig module), for new luceecoverage.Coverage()
			'cfmlMapping' = true
		};
	}

	/** server.json "luceecoverage" -> server.defaults.luceecoverage -> module settings (config modules.<slug>.*) -> defaults */
	function resolve( required struct serverJSON, required struct serverDefaults, required struct moduleSettings ) {
		var r = {};
		for ( var key in defaults() ) {
			r[ key ] = arguments.serverJSON.luceecoverage[ key ] ?: arguments.serverDefaults.luceecoverage[ key ] ?: arguments.moduleSettings[ key ] ?: defaults()[ key ];
		}
		return r;
	}

	/**
	 * include, exclude and options are put into one double-quoted JVM argument (ModuleConfig.onServerStart): a double quote, a line break or a NUL
	 * in them could close it and add arguments. Refused with a clear error, not stripped (a stripped path would silently be another path).
	 */
	function validate( required struct resolved ) {
		for ( var key in [ 'include', 'exclude', 'options' ] ) {
			var value = toString( arguments.resolved[ key ] ?: '' );
			for ( var i = 1; i <= len( value ); i++ ) {
				// 34 is the double quote, 10 and 13 the line breaks, 0 the NUL (compared by code: a NUL in a string literal or a regex is unreliable)
				if ( listFind( '34,10,13,0', asc( mid( value, i, 1 ) ) ) ) {
					throw( type='lucee-coverage', message='luceecoverage.#key# must not contain a double quote, a line break or a NUL character.', detail='It would end the quoted -javaagent argument of the JVM. Remove the character from [#key#] in server.json or server.defaults.' );
				}
			}
		}
	}
}
