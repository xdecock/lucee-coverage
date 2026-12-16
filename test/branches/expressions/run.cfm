<cfscript>
// Runs the fixtures with known arguments and lists the branches inside expressions that the agent's jump counts give.
header name="Content-Type" value="text/plain";
cov = new luceecoverage.Coverage(root = getDirectoryFromPath(getCurrentTemplatePath()), mapping = "/fixture", source = "src");
cov.begin();
h = new fixture.Hard();
for (args in [[true, true, false], [false, true, true], [true, false, true], [false, false, false]]) {
    for (fn in ["t01", "t02", "t03", "t04", "t05", "t06", "t08", "t09", "t10", "t11", "t12", "t17", "t18", "t20"]) {
        invoke(h, fn, {a: args[1], b: args[2], c: args[3]});
    }
}
h.t07(5); h.t07(20); h.t13(1); h.t14(1); h.t14(3); h.t15(2); h.t15(0); h.t16(1, 2); h.t19(1);
l = new fixture.Lit();
for (v in [1, 0]) { l.n1(v); l.n3(v); l.n4(v); l.n5(v); l.n6(v); l.n7(v); l.n9(v); l.n11(v); l.n12(v); l.n13(v); }
l.n2(1); l.n8(1, 1); l.n8(1, 2); l.n10(1); l.n10(0); l.n14(1); l.n15(1); l.n16(1); l.n17(1); l.n18(1);
tr = new fixture.Try();
for (fn in ["t1", "t2", "t3", "t4", "t5", "t6", "t7", "t8", "t9", "t10", "t11", "t12", "t13", "t14", "t15"]) {
    for (args in [[true, false], [false, false], [true, true], [false, true]]) {
        try { invoke(tr, fn, {a: args[1], boom: args[2]}); } catch (any ignored) { }
    }
}
fin = new fixture.Fin();
for (fn in ["f1", "f2", "f3", "f4", "f5", "f6"]) {
    for (args in [[true, false], [false, false], [true, true], [false, true]]) {
        try { invoke(fin, fn, {a: args[1], boom: args[2]}); } catch (any ignored) { }
    }
}
rest = new fixture.Rest();
for (fn in ["r1", "r2", "r3", "r4", "r5", "r6", "r7", "r8", "r9", "r10", "r11", "r12", "r13", "r14", "r15", "r16", "r17", "r18", "r19", "r20"]) {
    for (args in [[true, false], [false, false], [true, true], [false, true]]) {
        try { invoke(rest, fn, {a: args[1], boom: args[2]}); } catch (any ignored) { }
    }
}
m = new fixture.Multi();
m.m1(true, 1, 2); m.m1(false, 1, 2); m.m2(true, false); m.m2(true, true);
savecontent variable="ignored" {
    url.a = 1; url.b = 0; include "/fixture/hard.cfm";
    url.a = 0; url.b = 1; include "/fixture/hard.cfm";
    include "/fixture/loops.cfm";
}
measured = cov.measure();
cov.analyzeBranches(measured.files);
kinds = "ternary,and,or,elvis";
// the order of the folder is the one of the file system
measured.files.sort(function(a, b) { return compare(a.file, b.file); });
for (file in measured.files) {
    writeOutput("== " & file.file & chr(10));
    for (decision in file.branches ?: []) {
        if (!listFind(kinds, decision.kind)) continue;
        parts = [];
        for (arm in decision.arms) parts.append(arm.label & "=" & arm.hits);
        writeOutput(decision.kind & " line " & decision.line & " reached=" & decision.reached & " " & arrayToList(parts, " ") & chr(10));
    }
    if (structKeyExists(file, "expressionLinesNotMeasured")) writeOutput("statements not measured: " & file.expressionLinesNotMeasured & chr(10));
    for (u in file.expressionUnmeasured ?: []) writeOutput("  line " & u.line & ": " & u.expected & " jumps expected, " & u.actual & " found" & chr(10));
}
</cfscript>
