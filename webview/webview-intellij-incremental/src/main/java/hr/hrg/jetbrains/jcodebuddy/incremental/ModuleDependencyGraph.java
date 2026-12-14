package hr.hrg.jetbrains.jcodebuddy.incremental;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * The cross-module dependency graph: which modules must recompile when a module's declarations change.
 *
 * <p>The edges are read from the IDE's imported module model — the same {@code ModuleRootManager}
 * dependencies the initial compile's topological order walks — never from Maven (AGENTS.md § 2). Direct
 * edges are reversed ({@code X depends on Y} makes Y's dependents include X) and closed transitively:
 * when A depends on B and B depends on C, an API change in C must reach A's users too, because A sees
 * C's types through B's classpath.</p>
 *
 * <p>The graph answers <b>which modules</b> can even see a change; <b>which files</b> within them are
 * stale is the caller's type-name scan ({@code IncrementalBuildService#dependentsOf}). A module outside
 * this graph's dependents cannot resolve the changed type at all — its output is not on that module's
 * classpath — so it is never recompiled for the change.</p>
 */
final class ModuleDependencyGraph {

    /** Module name -> the modules that transitively depend on it, never including itself. */
    private final Map<String, Set<String>> dependents;

    private ModuleDependencyGraph(Map<String, Set<String>> dependents) {
        this.dependents = dependents;
    }

    /** Reverses direct "module depends on" edges into "is depended on by" edges and closes them transitively. */
    static ModuleDependencyGraph fromDirectDependents(Map<String, Set<String>> direct) {
        return new ModuleDependencyGraph(close(direct));
    }

    /**
     * The modules that transitively depend on {@code module}, excluding the module itself; empty when
     * nothing depends on it (or it is unknown to the graph).
     */
    Set<String> dependentsOf(String module) {
        return dependents.getOrDefault(module, Set.of());
    }

    /**
     * The transitive closure of the reverse graph: every module reachable from {@code module} by
     * following "is depended on by" edges. The visited set bounds each traversal, so a dependency cycle
     * is safe — and the starting module is never its own dependent, even around a cycle.
     */
    static Map<String, Set<String>> close(Map<String, Set<String>> direct) {
        Map<String, Set<String>> closed = new LinkedHashMap<>();
        for (String module : direct.keySet()) {
            Set<String> all = new LinkedHashSet<>();
            Deque<String> queue = new ArrayDeque<>(direct.getOrDefault(module, Set.of()));
            while (!queue.isEmpty()) {
                String next = queue.poll();
                if (next.equals(module) || !all.add(next)) {
                    continue;
                }
                queue.addAll(direct.getOrDefault(next, Set.of()));
            }
            closed.put(module, all);
        }
        return closed;
    }
}