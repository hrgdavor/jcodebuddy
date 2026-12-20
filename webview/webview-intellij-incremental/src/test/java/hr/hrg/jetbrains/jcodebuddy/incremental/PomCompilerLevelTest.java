package hr.hrg.jetbrains.jcodebuddy.incremental;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * The compiler level the incremental build honours is read from the module's POM chain, so a module Maven builds
 * at 17 must not receive Java 25 bytecode. These cover the property precedence, the ${...} resolution against the
 * chain, the parent inheritance and the old 1.x numbering.
 */
public class PomCompilerLevelTest {

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void releaseLiteralSetsSourceAndTargetTogether() throws Exception {
        Path module = pom("<properties><maven.compiler.release>17</maven.compiler.release></properties>");
        assertEquals(new PomCompilerLevel.Level(17, 17), PomCompilerLevel.javaLevel(module));
    }

    @Test
    public void aReferencedPropertyResolves() throws Exception {
        Path module = pom("<properties><java.version>17</java.version>"
                + "<maven.compiler.release>${java.version}</maven.compiler.release></properties>");
        assertEquals(new PomCompilerLevel.Level(17, 17), PomCompilerLevel.javaLevel(module));
    }

    @Test
    public void theParentChainSuppliesTheLevel() throws Exception {
        Files.writeString(temporary.getRoot().toPath().resolve("pom.xml"),
                pomBody("<properties><maven.compiler.release>17</maven.compiler.release></properties>"));
        Path child = temporary.newFolder("child").toPath();
        Files.writeString(child.resolve("pom.xml"),
                pomBody("<parent><relativePath>../pom.xml</relativePath></parent>"));
        assertEquals(new PomCompilerLevel.Level(17, 17), PomCompilerLevel.javaLevel(child));
    }

    @Test
    public void sourceAndTargetMayDiffer() throws Exception {
        Path module = pom("<properties><maven.compiler.source>17</maven.compiler.source>"
                + "<maven.compiler.target>11</maven.compiler.target></properties>");
        assertEquals(new PomCompilerLevel.Level(17, 11), PomCompilerLevel.javaLevel(module));
    }

    @Test
    public void sourceAloneSetsTheTargetToo() throws Exception {
        Path module = pom("<properties><maven.compiler.source>11</maven.compiler.source></properties>");
        assertEquals(new PomCompilerLevel.Level(11, 11), PomCompilerLevel.javaLevel(module));
    }

    @Test
    public void noDeclaredLevelIsNull() throws Exception {
        Path module = pom("<properties><project.build.sourceEncoding>UTF-8</project.build.sourceEncoding></properties>");
        assertNull(PomCompilerLevel.javaLevel(module));
    }

    @Test
    public void anUnresolvableReferenceIsNull() throws Exception {
        Path module = pom("<properties>"
                + "<maven.compiler.release>${undefined.java.version}</maven.compiler.release></properties>");
        assertNull(PomCompilerLevel.javaLevel(module));
    }

    @Test
    public void theOnePrefixMeansTheOldNumbering() throws Exception {
        Path module = pom("<properties><maven.compiler.source>1.8</maven.compiler.source>"
                + "<maven.compiler.target>1.8</maven.compiler.target></properties>");
        assertEquals(new PomCompilerLevel.Level(8, 8), PomCompilerLevel.javaLevel(module));
    }

    /** A module POM in its own folder holding {@code inner}, returning the module directory. */
    private Path pom(String inner) throws IOException {
        Path module = temporary.newFolder().toPath();
        Files.writeString(module.resolve("pom.xml"), pomBody(inner));
        return module;
    }

    private static String pomBody(String inner) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<project>\n    " + inner + "\n</project>\n";
    }
}