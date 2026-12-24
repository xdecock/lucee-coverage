component {
  property name="x";
  function a() { var s = "x#1 ? 2 : 3#"; return s; }
  function b(x) {
    var r = x
      ? 1
      : 2;
    var t = x &&
       y || z;
    if (x
      && y) { return 3; }
    return r;
  }
  function c() { try { return 1; } finally { x = a() ? 1 : 2; } }
  function d() { for (var i = 0; i < 2; i++) { try { if (i) continue; } catch (any e) { break; } } }
  function e() { while (true) { if (x) { return a ? 1 : 2; } } }
}
