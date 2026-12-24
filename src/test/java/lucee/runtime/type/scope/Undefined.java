package lucee.runtime.type.scope;

/** A stand-in for Lucee's undefined scope: the receiver of the lookup that a {@code null} default compiles to. */
public interface Undefined {
    Object get(Object key);
}
