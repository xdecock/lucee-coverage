component {
	// pins: the default of an argument that is an expression is a statement of its line (hits: the evaluations, 0 when no call needed it); a literal default is not
	function literal( x = "lit", y = 1, z = true ) {
		return x;
	}
	function expression( x = now() ) {
		return isDate( x );
	}
	function alwaysGiven( x = now() ) {
		return x;
	}
	function never( x = createUUID() ) {
		return x;
	}
	function twoOnOneLine( a = now(), b = createUUID() ) { return 1; }
	function mixed(
		a = 1,
		b = dateAdd( "d",
			1,
			now() ),
		c = "c"
	) {
		return b;
	}
	function containers( a = [], b = { k: 1 } ) {
		return a;
	}
	function makeClosure() {
		var f = function( a = now(), b = 2 ) {
			return b;
		};
		return f;
	}
	// more than ten functions: Lucee compiles the defaults into udfDefaultValue1, udfDefaultValue2
	function f1( x = now() ) { return 1; }
	function f2( x = "lit2" ) { return 2; }
	function f3( x = now() ) { return 3; }
	function f4( x = now() ) { return 4; }
	function f5( x = now() ) { return 5; }
	function f6( x = now() ) { return 6; }
	function f7( x = now() ) { return 7; }
	function f8( x = now() ) { return 8; }
	function f9( x = now() ) { return 9; }
	function f10( x = now() ) { return 10; }
	function f11( x = now() ) { return 11; }
	function f12( x = now() ) { return 12; }
}
