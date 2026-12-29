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
 * at 17 must not receive Java 25 bytecode. These cover the property precedence, the compiler plugin's own
 * configuration (the shape a server checkout states its level in), the {@code ${...}} resolution against the chain,
 * the parent inheritance, the old 1.x numbering, and the profile strip.
 */
public class PomCompilerLevelTest {

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    // ── maven.compiler.* properties ────────────────────────────────────────────────────────────────────────

    @Test
    public void releaseLiteralSetsSourceAndTargetTogether() throws Exception {
        Path module = pom("<properties><maven.compiler.release>17</maven.compiler.release></properties>");
        assertEquals(new PomCompilerLevel.Level(17, 17, "maven.compiler.release"),
                PomCompilerLevel.javaLevel(module));
    }

    @Test
    public void aReferencedPropertyResolves() throws Exception {
        Path module = pom("<properties><java.version>17</java.version>"
                + "<maven.compiler.release>${java.version}</maven.compiler.release></properties>");
        assertEquals(new PomCompilerLevel.Level(17, 17, "maven.compiler.release"),
                PomCompilerLevel.javaLevel(module));
    }

    @Test
    public void theParentChainSuppliesTheLevel() throws Exception {
        Files.writeString(temporary.getRoot().toPath().resolve("pom.xml"),
                pomBody("<properties><maven.compiler.release>17</maven.compiler.release></properties>"));
        Path child = temporary.newFolder("child").toPath();
        Files.writeString(child.resolve("pom.xml"),
                pomBody("<parent><relativePath>../pom.xml</relativePath></parent>"));
        assertEquals(new PomCompilerLevel.Level(17, 17, "maven.compiler.release"),
                PomCompilerLevel.javaLevel(child));
    }

    @Test
    public void sourceAndTargetMayDiffer() throws Exception {
        Path module = pom("<properties><maven.compiler.source>17</maven.compiler.source>"
                + "<maven.compiler.target>11</maven.compiler.target></properties>");
        assertEquals(new PomCompilerLevel.Level(17, 11, "maven.compiler.source"),
                PomCompilerLevel.javaLevel(module));
    }

    @Test
    public void sourceAloneSetsTheTargetToo() throws Exception {
        Path module = pom("<properties><maven.compiler.source>11</maven.compiler.source></properties>");
        assertEquals(new PomCompilerLevel.Level(11, 11, "maven.compiler.source"),
                PomCompilerLevel.javaLevel(module));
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
        assertEquals(new PomCompilerLevel.Level(8, 8, "maven.compiler.source"),
                PomCompilerLevel.javaLevel(module));
    }

    // ── the compiler plugin's <configuration> ──────────────────────────────────────────────────────────────

    @Test
    public void theCompilerPluginConfigurationDecidesTheLevel() throws Exception {
        // The server-checkout shape: the module states source/target in the plugin's configuration, and the number
        // comes from the parent chain's java.version property.
        Path module = pom("<properties><java.version>21</java.version></properties>"
                + compilerPluginBlock("<source>${java.version}</source><target>${java.version}</target>"));
        assertEquals(new PomCompilerLevel.Level(21, 21, "maven-compiler-plugin <source>"),
                PomCompilerLevel.javaLevel(module));
    }

    @Test
    public void thePluginConfigurationOverridesTheProperty() throws Exception {
        // Maven merges a plugin configuration over the property default: the configuration wins.
        Path module = pom("<properties><maven.compiler.source>11</maven.compiler.source></properties>"
                + compilerPluginBlock("<source>17</source>"));
        assertEquals(new PomCompilerLevel.Level(17, 17, "maven-compiler-plugin <source>"),
                PomCompilerLevel.javaLevel(module));
    }

    @Test
    public void aConfiguredReleaseSetsTheTrio() throws Exception {
        Path module = pom(compilerPluginBlock("<release>21</release>"));
        assertEquals(new PomCompilerLevel.Level(21, 21, "maven-compiler-plugin <release>"),
                PomCompilerLevel.javaLevel(module));
    }

    @Test
    public void aConfiguredReleaseBeatsAPropertySource() throws Exception {
        // release sets source, compliance and target together, whatever the source property says.
        Path module = pom("<properties><maven.compiler.source>11</maven.compiler.source></properties>"
                + compilerPluginBlock("<release>21</release>"));
        assertEquals(new PomCompilerLevel.Level(21, 21, "maven-compiler-plugin <release>"),
                PomCompilerLevel.javaLevel(module));
    }

    @Test
    public void theNearestConfigurationWins() throws Exception {
        Files.writeString(temporary.getRoot().toPath().resolve("pom.xml"),
                pomBody("<properties><java.version>17</java.version></properties>"
                        + compilerPluginBlock("<source>${java.version}</source>")));
        Path child = temporary.newFolder("child").toPath();
        Files.writeString(child.resolve("pom.xml"),
                pomBody("<parent><relativePath>../pom.xml</relativePath></parent>"
                        + compilerPluginBlock("<source>21</source>")));
        assertEquals(new PomCompilerLevel.Level(21, 21, "maven-compiler-plugin <source>"),
                PomCompilerLevel.javaLevel(child));
    }

    @Test
    public void aChildWithoutAConfigurationInheritsTheParents() throws Exception {
        Files.writeString(temporary.getRoot().toPath().resolve("pom.xml"),
                pomBody(compilerPluginBlock("<source>17</source>")));
        Path child = temporary.newFolder("child").toPath();
        Files.writeString(child.resolve("pom.xml"),
                pomBody("<parent><relativePath>../pom.xml</relativePath></parent>"
                        + "<build><plugins><plugin><artifactId>maven-jar-plugin</artifactId></plugin></plugins></build>"));
        assertEquals(new PomCompilerLevel.Level(17, 17, "maven-compiler-plugin <source>"),
                PomCompilerLevel.javaLevel(child));
    }

    @Test
    public void aManagedConfigurationAppliesToABareDeclaration() throws Exception {
        // The plugin is declared without configuration; the level comes from pluginManagement.
        Path module = pom("<build><pluginManagement><plugins>"
                + compilerPluginBlock("<source>17</source>")
                + "</plugins></pluginManagement><plugins>"
                + "<plugin><artifactId>maven-compiler-plugin</artifactId></plugin>"
                + "</plugins></build>");
        assertEquals(new PomCompilerLevel.Level(17, 17, "maven-compiler-plugin <source>"),
                PomCompilerLevel.javaLevel(module));
    }

    @Test
    public void aProfileConfigurationIsStripped() throws Exception {
        // A level stated only inside a profile is missed, never wrongly applied: profile activation is not
        // evaluated, the same conservative direction the properties take.
        Path module = pom("<profiles><profile><build><plugins>"
                + compilerPluginBlock("<source>17</source>")
                + "</plugins></build></profile></profiles>");
        assertNull(PomCompilerLevel.javaLevel(module));
    }

    @Test
    public void anUnresolvableConfigurationValueFallsThroughToTheProperty() throws Exception {
        // A configuration reference the chain cannot resolve is absent, not guessed — and the property below it
        // still stands.
        Path module = pom("<properties><maven.compiler.source>11</maven.compiler.source></properties>"
                + compilerPluginBlock("<source>${undefined.java.version}</source>"));
        assertEquals(new PomCompilerLevel.Level(11, 11, "maven.compiler.source"),
                PomCompilerLevel.javaLevel(module));
    }

    @Test
    public void anExecutionConfigurationIsNotThePluginLevel() throws Exception {
        // An execution's <configuration> belongs to that goal, not to the plugin's compile; the plugin-level
        // value is the one the build compiles with.
        Path module = pom("<build><plugins><plugin><artifactId>maven-compiler-plugin</artifactId>"
                + "<executions><execution><id>default-compile</id><configuration>"
                + "<source>11</source></configuration></execution></executions>"
                + "<configuration><source>17</source></configuration>"
                + "</plugin></plugins></build>");
        assertEquals(new PomCompilerLevel.Level(17, 17, "maven-compiler-plugin <source>"),
                PomCompilerLevel.javaLevel(module));
    }

    /** A {@code <build><plugins>} section declaring the compiler plugin with {@code inner} as its configuration. */
    private static String compilerPluginBlock(String inner) {
        return "<build><plugins><plugin><artifactId>maven-compiler-plugin</artifactId>"
                + "<configuration>" + inner + "</configuration>"
                + "</plugin></plugins></build>";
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