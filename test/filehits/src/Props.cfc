component accessors="true" {

	property
		name="first"
		type="string"
		default="a";

	property name="second" type="numeric" default="2";

	variables.total = 1
		+ 2
		+ 3;

	function run() {
		var x = compute(
			1,
			2
		);
		return x;
	}

	function compute( a, b ) {
		return a + b;
	}

}
