package hr.hrg.jetbrains.jcodebuddy.incremental;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import org.eclipse.jdt.internal.compiler.batch.Main;

import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * The incremental pass recompiles unchanged users only when a changed file's declaration shape moved. These tests pin
 * the two halves of that decision: a removed supertype must register, a body edit must not.
 */
public class TypeApiSignatureTest {

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void aRemovedSupertypeChangesTheSignatureAndABodyEditDoesNot() throws Exception {
        Path source = temporary.newFolder("src").toPath();
        Path output = temporary.newFolder("out").toPath();

        Path parent = source.resolve("A.java");
        Path child = source.resolve("B.java");
        Files.writeString(parent, "package p; public interface A { void x(); }");
        Files.writeString(child, "package p; public interface B extends A { }");
        assertTrue(compile(output, parent, child));

        Path childClass = output.resolve("p").resolve("B.class");
        String withSupertype = IncrementalBuildService.apiSignature(childClass);
        assertNotNull("a compiled class file must produce a signature", withSupertype);
        assertTrue("the supertype is part of the shape: " + withSupertype, withSupertype.contains("p/A"));

        // Removing the supertype is exactly the edit that left stale users behind: B itself still compiles.
        Files.writeString(child, "package p; public interface B { }");
        assertTrue(compile(output, child));
        String withoutSupertype = IncrementalBuildService.apiSignature(childClass);
        assertNotEquals("removing an interface from a larger interface must change the signature",
                withSupertype, withoutSupertype);

        // A method body edit is not a declaration change and must not trigger a project-wide dependent pass.
        Path ordinary = source.resolve("C.java");
        Files.writeString(ordinary, "package p; public class C { int value() { return 1; } }");
        assertTrue(compile(output, ordinary));
        Path ordinaryClass = output.resolve("p").resolve("C.class");
        String before = IncrementalBuildService.apiSignature(ordinaryClass);
        Files.writeString(ordinary, "package p; public class C { int value() { int n = 1; return n + 1; } }");
        assertTrue(compile(output, ordinary));
        assertEquals("a body edit must not look like an API change", before,
                IncrementalBuildService.apiSignature(ordinaryClass));
    }

    @Test
    public void declaredTypeNamesContainsTheFileNameAndTopLevelTypes() throws Exception {
        Path source = temporary.newFolder("names").toPath().resolve("Big.java");
        Files.writeString(source, "package p; public interface Big { }\nclass Helper { }");
        assertTrue(IncrementalBuildService.declaredTypeNames(source).contains("Big"));
        assertTrue(IncrementalBuildService.declaredTypeNames(source).contains("Helper"));
    }

    @Test
    public void declaredTypeNamesCoversEveryTopLevelKindAtColumnZero() throws Exception {
        Path file = temporary.newFolder("kinds").toPath().resolve("Kinds.java");
        Files.writeString(file, """
                package p;
                public final class Outer {
                    class Nested {}
                }
                interface Plain {}
                enum Kind { A }
                record Point(int x) {}
                @interface Marker {}
                public sealed interface Shape permits Circle {}
                """);
        Set<String> names = IncrementalBuildService.declaredTypeNames(file);
        assertTrue(names.containsAll(Set.of("Kinds", "Outer", "Plain", "Kind", "Point", "Marker", "Shape")));
        // An indented nested type is reachable through its outer name and must not be listed separately.
        assertFalse(names.contains("Nested"));
        // The permits clause names a type the file does not declare.
        assertFalse(names.contains("Circle"));
    }

    @Test
    public void declaredTypeNamesFallsBackToTheFileNameWhenTheSourceCannotBeRead() {
        Path missing = temporary.getRoot().toPath().resolve("Gone.java");
        assertEquals(Set.of("Gone"), IncrementalBuildService.declaredTypeNames(missing));
    }

    private static boolean compile(Path output, Path... files) {
        List<String> arguments = new ArrayList<>(List.of("-d", output.toString(), "-proc:none",
                "-classpath", output.toString()));
        for (Path file : files) {
            arguments.add(file.toString());
        }
        // The test JVM has no javac (a JRE), and the compiler under test is ECJ anyway: use its batch entry point.
        Main compiler = new Main(new PrintWriter(System.out), new PrintWriter(System.err), false);
        return compiler.compile(arguments.toArray(String[]::new));
    }
}
