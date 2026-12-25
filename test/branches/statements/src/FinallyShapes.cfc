component {

	// Lucee writes the body of a finally up to three times: a loop or a try in it has its jump labels visited more than once, which with the
	// execution log on made the compiler of Lucee 5.3 to 6.2 throw a NullPointerException (in ASM's visitMaxs) for the whole page (agent: fresh labels)

	function forInFinally( required array values ) {
		var total = 0;
		try {
			total++;
		} finally {
			for ( var i = 1; i <= arrayLen( values ); i++ ) {
				total += values[ i ];
			}
		}
		return total;
	}

	function whileInFinally( required numeric count ) {
		var total = 0;
		try {
			total++;
		} finally {
			while ( count > 0 ) {
				total += count;
				count--;
			}
		}
		return total;
	}

	function doWhileInFinally( required numeric count ) {
		var total = 0;
		try {
			total++;
		} finally {
			do {
				total += count;
				count--;
			} while ( count > 0 );
		}
		return total;
	}

	function eachInFinally( required array values ) {
		var total = 0;
		try {
			total++;
		} finally {
			for ( var value in values ) {
				total += value;
			}
		}
		return total;
	}

	function tryInFinally( required string how ) {
		var total = 0;
		try {
			total++;
		} finally {
			try {
				if ( how == "throw" ) {
					throw( type = "fixture", message = "thrown in a finally" );
				}
				total += 10;
			} catch ( fixture e ) {
				total += 100;
			}
		}
		return total;
	}

	// the shape of TestBox's testBundle(): the finally closes something that may not exist, and the close is a try
	function guardedCloseInFinally( required boolean open ) {
		var closed = false;
		try {
			var resource = { close : function() { closed = true; } };
			if ( !open ) {
				structDelete( local, "resource" );
			}
		} catch ( any e ) {
			throw( type = "fixture", message = e.message );
		} finally {
			if ( !isNull( local.resource ) ) {
				try {
					resource.close();
				} catch ( any e ) {
					closed = false;
				}
			}
		}
		return closed;
	}

}
