component {
    function u1(m) { var x = fixture.ElvisThrowStatic::lv(m) ?: "d"; return x; }
    // a class held in a variable is looked up as a class name: the left side throws at every call and a is returned (Lucee 6.0 and later;
    // Lucee 5 throws it to the catch). record.cfm calls it twice, so the truth is left=0 right=2
    function u2(a) { try { return arguments.k::f() ?: a; } catch (any e) { return 0; } }
}
