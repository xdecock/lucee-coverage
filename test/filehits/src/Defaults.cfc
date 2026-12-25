component {

	function init( numeric a = 1 + 2, string b = left( "hello", 3 ), array c = [ 1, 2 ] ) {
		variables.a = arguments.a;
		return this;
	}

	static {
		v1 = 1;
		v2 = v1 + 1;
	}

	function never( x = now() ) {
		return x;
	}

}
