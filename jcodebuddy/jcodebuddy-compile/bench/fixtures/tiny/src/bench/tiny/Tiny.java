package bench.tiny;

/**
 * The tiny compile-bench fixture: one small class, one class file.
 *
 * <p>It measures ECJ's floor for the smallest unit the plugin can compile — the warm single-file edit
 * of an ordinary class has nothing left to amortise here, so whatever wall time remains is the floor
 * Phase 3 compares against the 10 ms target. Dependency-free on purpose: java.base only, so the
 * fixture compiles with an empty classpath.</p>
 */
public class Tiny {

    private final String name;

    public Tiny(String name) {
        this.name = name;
    }

    public String greet() {
        return "hello, " + name;
    }
}