package hr.hrg.jetbrains.jcodebuddy.incremental;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * The lock is committed, so its bytes must depend on the resolved coordinates and nothing else: the order the IDE
 * happens to hand the classpath in must not reach the file, or every session produces a diff that says nothing.
 */
public class ClasspathLockTest {

    private static final String ALPHA = "/home/u/.m2/repository/com/a/alpha/2.0/alpha-2.0.jar";
    private static final String MIDDLE = "/home/u/.m2/repository/com/m/middle/3.1/middle-3.1.jar";
    private static final String ZETA = "/home/u/.m2/repository/com/z/zeta/1.0/zeta-1.0.jar";

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void coordinatesAreSortedAndDeduplicatedWhateverTheInputOrder() {
        assertEquals(List.of("com.a:alpha:2.0", "com.m:middle:3.1", "com.z:zeta:1.0"),
                ClasspathLock.coordinates(List.of(ZETA, ALPHA, MIDDLE, ZETA)));
        assertEquals(List.of("com.a:alpha:2.0", "com.m:middle:3.1", "com.z:zeta:1.0"),
                ClasspathLock.coordinates(List.of(ALPHA, MIDDLE, ZETA)));
    }

    @Test
    public void theWrittenLockIsSortedAndIndependentOfTheClasspathOrder() throws Exception {
        Path module = temporary.newFolder("module").toPath();
        ClasspathLock.write(module, List.of(ZETA, ALPHA, MIDDLE));
        Path lock = ClasspathLock.file(module);

        assertEquals(List.of("com.a:alpha:2.0", "com.m:middle:3.1", "com.z:zeta:1.0"),
                Files.readAllLines(lock));
        String firstWrite = Files.readString(lock);

        // A second resolution that lists the same jars in another order must produce the same bytes, which is what
        // keeps a commit of this file meaningful.
        ClasspathLock.write(module, List.of(MIDDLE, ZETA, ALPHA));
        assertEquals(firstWrite, Files.readString(lock));
    }

    @Test
    public void coordinateReadsOnlyMavenRepositoryJarsWithTheArtifactLayout() {
        assertEquals("com.a:alpha:2.0",
                ClasspathLock.coordinate("/home/u/.m2/repository/com/a/alpha/2.0/alpha-2.0.jar"));
        assertEquals("org.junit.jupiter:junit-jupiter-api:5.10.0",
                ClasspathLock.coordinate("/home/u/.m2/repository/org/junit/jupiter/junit-jupiter-api/5.10.0/"
                        + "junit-jupiter-api-5.10.0.jar"));
        // Windows separators name the same artifacts.
        assertEquals("com.a:alpha:2.0",
                ClasspathLock.coordinate("C:\\Users\\u\\.m2\\repository\\com\\a\\alpha\\2.0\\alpha-2.0.jar"));
        // Not coordinates: sources/javadoc attachments, non-jars, paths outside a repository, a file whose
        // name does not start with its directory's artifact-version, and a null entry.
        assertNull(ClasspathLock.coordinate("/home/u/.m2/repository/com/a/alpha/2.0/alpha-2.0-sources.jar"));
        assertNull(ClasspathLock.coordinate("/home/u/.m2/repository/com/a/alpha/2.0/alpha-2.0.pom"));
        assertNull(ClasspathLock.coordinate("/home/u/.m2/repository/com/a/alpha/2.0/beta-2.0.jar"));
        assertNull(ClasspathLock.coordinate("/home/u/sdk/17/classes"));
        assertNull(ClasspathLock.coordinate(null));
    }

    @Test
    public void pomHashesCoverTheParentChainAndSurviveLineEndingChanges() throws Exception {
        Path root = temporary.newFolder("root").toPath();
        Path campaign = Files.createDirectories(root.resolve("modules").resolve("campaign"));
        Files.writeString(root.resolve("pom.xml"),
                "<project><artifactId>root</artifactId><version>1.0</version></project>\n");
        String campaignPom = "<project><parent><relativePath>../../pom.xml</relativePath></parent>\n"
                + "<artifactId>campaign</artifactId></project>\n";
        Files.writeString(campaign.resolve("pom.xml"), campaignPom);

        assertEquals(List.of(campaign.resolve("pom.xml").toAbsolutePath().normalize(),
                        root.resolve("pom.xml").toAbsolutePath().normalize()),
                ClasspathLock.pomFiles(campaign));

        String hashes = ClasspathLock.pomHashes(campaign);
        String[] lines = hashes.split("\n");
        assertEquals(2, lines.length);
        assertTrue("the module's own POM comes first: " + lines[0], lines[0].endsWith("  pom.xml"));
        assertTrue("then the parent: " + lines[1], lines[1].endsWith("  ../../pom.xml"));
        assertTrue("each line is a WyHash: " + lines[0], lines[0].matches("[0-9a-f]{16}  pom\\.xml"));
        assertTrue("the parent line is a WyHash too: " + lines[1],
                lines[1].matches("[0-9a-f]{16}  \\.\\./\\.\\./pom\\.xml"));

        // AGENTS.md § 0.1: the companion hashes POM content, so a CRLF/LF checkout difference must not look
        // like a POM change — otherwise every developer's lock is stale on every other's machine.
        Files.writeString(campaign.resolve("pom.xml"), campaignPom.replace("\n", "\r\n"));
        assertEquals(hashes, ClasspathLock.pomHashes(campaign));

        // A changed parent POM is exactly what the companion exists to catch.
        Files.writeString(root.resolve("pom.xml"),
                "<project><artifactId>root</artifactId><version>1.1</version></project>");
        assertNotEquals("a changed parent POM must invalidate the lock", hashes, ClasspathLock.pomHashes(campaign));
    }

    @Test
    public void writeWithHashesWritesTheLockAndItsCompanion() throws Exception {
        Path module = temporary.newFolder("mod").toPath();
        Files.writeString(module.resolve("pom.xml"), "<project/>");
        int entries = ClasspathLock.writeWithHashes(module, List.of(ALPHA, MIDDLE));
        assertEquals(2, entries);
        assertEquals(List.of("com.a:alpha:2.0", "com.m:middle:3.1"),
                Files.readAllLines(ClasspathLock.file(module)));
        assertTrue(Files.isRegularFile(ClasspathLock.hashFile(module)));
        assertEquals(ClasspathLock.pomHashes(module), Files.readString(ClasspathLock.hashFile(module)));
    }
}
