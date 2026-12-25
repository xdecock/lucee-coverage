component extends="PseudoStatic" {
	static {
		childCounter = 1;
	}
	function runChild() {
		return static.childCounter;
	}
}
