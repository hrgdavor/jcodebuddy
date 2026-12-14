package hr.hrg.jetbrains.jcodebuddy.incremental;

import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The module dependency graph's closure rules: transitive reach through "is depended on by" edges, cycle
 * safety, and the exclusion of a module from its own dependents.
 */
public class ModuleDependencyGraphTest {

    private static Map<String, Set<String>> direct(Object... pairs) {
        // pairs alternate: depended-upon module name, then the module that depends on it
        Map<String, Set<String>> direct = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            direct.computeIfAbsent((String) pairs[i], ignored -> new LinkedHashSet<>())
                    .add((String) pairs[i + 1]);
        }
        return direct;
    }

    @Test
    public void transitiveDependentsReachThroughIntermediateModules() {
        // A depends on B, B depends on C: an API change in C must reach A's users through B.
        ModuleDependencyGraph graph = ModuleDependencyGraph.fromDirectDependents(direct("C", "B", "B", "A"));
        assertEquals(Set.of("B", "A"), graph.dependentsOf("C"));
        assertEquals(Set.of("A"), graph.dependentsOf("B"));
        assertEquals(Set.of(), graph.dependentsOf("A"));
    }

    @Test
    public void diamondDependentsAreReachedOnce() {
        // D depends on B and C; B and C both depend on A.
        ModuleDependencyGraph graph = ModuleDependencyGraph.fromDirectDependents(direct("A", "B", "A", "C", "B", "D", "C", "D"));
        assertEquals(Set.of("B", "C", "D"), graph.dependentsOf("A"));
        assertEquals(Set.of("D"), graph.dependentsOf("B"));
    }

    @Test
    public void cycleIsSafeAndNeverIncludesTheModuleItself() {
        ModuleDependencyGraph graph = ModuleDependencyGraph.fromDirectDependents(direct("A", "B", "B", "A"));
        assertEquals(Set.of("B"), graph.dependentsOf("A"));
        assertEquals(Set.of("A"), graph.dependentsOf("B"));
        assertFalse(graph.dependentsOf("A").contains("A"));
    }

    @Test
    public void unknownModuleHasNoDependents() {
        ModuleDependencyGraph graph = ModuleDependencyGraph.fromDirectDependents(direct("A", "B"));
        assertTrue(graph.dependentsOf("nowhere").isEmpty());
    }
}