component extends="testbox.system.BaseSpec" {

    function run() {
        describe("Calc.sign", function() {
            it("is 1 for a positive number", function() {
                expect(new fixture.Calc().sign(5)).toBe(1);
            });
            it("is -1 for a negative number", function() {
                expect(new fixture.Calc().sign(-2)).toBe(-1);
            });
        });
    }

}
