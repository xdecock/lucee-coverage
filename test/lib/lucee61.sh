# Sourced by test/shared/run.sh and test/integration.sh: a known bug of Lucee 6.1 that fails a run now and then, with or without this project.
# Lucee generates a small class for every Java method CFML calls, and writes it to <config>/dynclasses without the lock its readers take: a request that calls a
# method for the first time while another request is writing that class reads half a file ("java.lang.ClassFormatError: Truncated class file", only
# "catch (Exception)" around it). Lucee 6.2 locks both sides (commit 8f60aae, LDEV-5120); 6.1.2.47 has no setting that avoids it (LDEV-5038).
# On a Map, a Number and the other types CFML has member functions for, Lucee drops that error and says "The function [x] does not exist in the Struct": not
# matched here, any method name would be. The product locks forRequest() (cfml/Coverage.cfc) and test/per-request/setup.cfm makes the first calls alone.
# The run is made a second time: the class files are complete by then. Only for that trace, DynamicInvoker.java:173 being the unlocked read of 6.1.2.47: any
# other failure, a ClassFormatError of a page class included, stays a failure.
lucee61_truncated_class() {   # lucee61_truncated_class <output file>: does it show that bug
  grep -q 'Truncated class file' "$1" && grep -qF 'lucee.transformer.dynamic.DynamicInvoker.createInstance(DynamicInvoker.java:173)' "$1"
}
LUCEE61_NOTICE='RETRY: Lucee 6.1 bug, a generated class read while another request writes it (test/lib/lucee61.sh); running once more'
