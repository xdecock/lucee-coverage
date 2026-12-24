/**
 * The subject of the execution probe (ExecQuirks.cfc / ExecQuirks.java): one function per behaviour of the engine's execution log, run once.
 * What needs template markup is in ExecProbeTemplate.cfm, which run() includes.
 * The marks (@name, in a comment) say which line is which; ExecQuirks reads the lines the log recorded and compares them to the marks.
 * Keep one statement a line and do not move a mark without changing both ExecQuirks implementations: the probe reads this file's own text.
 */
component {

    static {
        probeStatic = 1; // @static
    }

    function doWhile() {
        var i = 0; // @do-pre
        do { // @do-open
            i = i + 1; // @do-body
        } while ( i < 2 );
        return i; // @do-after
    }

    function defaults(
        a =
            1, // @default
        b = 2,
        c = now() // @default-expression
    ) {
        return a + b; // @default-body
    }

    function tryFinally( flag ) {
        var out = 0; // @tf-pre
        try {
            return flag ? 1 : 2; // @tf-return
        } finally {
            out = 3; // @tf-finally
        }
    }

    function run() {
        doWhile();
        defaults();
        tryFinally( true );
        savecontent variable="local.output" {
            include "ExecProbeTemplate.cfm";
        }
        return true;
    }
}
