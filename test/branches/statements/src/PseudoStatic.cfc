component {
	static {
		COLORS = {
			a : 1,
			b : 2
		};
		counter = 0;
	}
	static function sf() {
		return 1;
	}
	function run() {
		return static.COLORS.a;
	}
}
