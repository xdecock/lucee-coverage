component {
  function f1(a, b) {
    for (;;) { if (a) break; }
    for (var i = 0; i < 3 && a; i++) { b = i ?: 1; }
    for (var k in a) { try { b = k; } catch (any e) { b = null; } finally { a = 1; } }
    while (a || b) { a = !a; break; }
    do { a = a ? b : 0; } while (a && b);
    switch (a) { case 1: case 2: b = 1; break; case 3: if (b) { return 1; } default: b = 2; }
    var fn = function(x) { return x ? 1 : (x && b ? 2 : 3); };
    var l = (x) => x ?: "d";
    return a?.b ?: (b ? 1 : 2);
  }
  function f2(a) {
    try { if (a) { return 1; } throw "x"; } catch (Foo e) { return 2; } catch (any e) { writeOutput(a ? 1 : 2); }
    try { a = 1; } catch (any e) { }
    if (a) a = 1; else if (b) a = 2; else a = 3;
    if (a) { } else { }
    return [a ? 1 : 2, {k: a && b}, "#a ? 1 : 2#", a ?: (b ?: 3)];
  }
}
