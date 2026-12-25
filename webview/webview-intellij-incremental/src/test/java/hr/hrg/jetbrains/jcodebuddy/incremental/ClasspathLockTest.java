package hr.hrg.jetbrains.jcodebuddy.incremental;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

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
        ClasspathLock.write(module, List.of(ZETA, ALPHA, MIDDLE), null);
        Path lock = ClasspathLock.file(module);

        assertEquals(List.of("com.a:alpha:2.0", "com.m:middle:3.1", "com.z:zeta:1.0"),
                Files.readAllLines(lock));
        String firstWrite = Files.readString(lock);

        // A second resolution that lists the same jars in another order must produce the same bytes, which is what
        // keeps a commit of this file meaningful.
        ClasspathLock.write(module, List.of(MIDDLE, ZETA, ALPHA), null);
        assertEquals(firstWrite, Files.readString(lock));
    }

    @Test
    public void projectSubmoduleDependenciesLeaveTheLockAsRelativeReferences() throws Exception {
        // Observed 2026-12-24: a lock of bare coordinates left a runner outside the IDE unable to rebuild the
        // module's classpath — the sibling modules' build outputs, the entries type resolution actually needs,
        // were the ones the writer dropped. They leave the file as references relative to the project root,
        // in one sorted list with the coordinates, so the committed bytes stay stable.
        Path root = temporary.newFolder("project").toPath();
        Path module = Files.createDirectories(root.resolve("modules").resolve("campaign"));
        Path api = Files.createDirectories(root.resolve("modules").resolve("api"));
        Path sibling = Files.createDirectories(api.resolve("target").resolve("classes"));
        Path own = Files.createDirectories(module.resolve("target").resolve("classes"));
        Path outside = temporary.newFolder("sdk").toPath().resolve("classes");
        // A sibling the IDE resolved to an installed jar: a coordinate, but an in-project one.
        String apiJar = "/home/u/.m2/repository/com/a/api/2.0/api-2.0.jar";
        Map<String, Path> reactor = Map.of("api", api);

        assertEquals("the sibling's build output as a root-relative reference",
                List.of("modules/api/target/classes"),
                ClasspathLock.lines(module, List.of(sibling.toString()), root, reactor));
        assertEquals("an installed jar of a reactor module is the module's build output, not a coordinate",
                List.of("modules/api/target/classes"),
                ClasspathLock.lines(module, List.of(apiJar), root, reactor));
        assertEquals("without the reactor map the coordinate stands, as it always has",
                List.of("com.a:api:2.0"),
                ClasspathLock.lines(module, List.of(apiJar), root, Map.of()));

        ClasspathLock.write(module, List.of(ZETA, sibling.toString(), apiJar, own.toString(), outside.toString()),
                root, reactor);
        assertEquals("the sibling and its installed jar are one reference; the module's own output and anything "
                        + "outside the project stay out; coordinates and references share one sorted list",
                List.of("com.z:zeta:1.0", "modules/api/target/classes"),
                Files.readAllLines(ClasspathLock.file(module)));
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
        int entries = ClasspathLock.writeWithHashes(module, List.of(ALPHA, MIDDLE), null);
        assertEquals(2, entries);
        assertEquals(List.of("com.a:alpha:2.0", "com.m:middle:3.1"),
                Files.readAllLines(ClasspathLock.file(module)));
        assertTrue(Files.isRegularFile(ClasspathLock.hashFile(module)));
        assertEquals(ClasspathLock.pomHashes(module), Files.readString(ClasspathLock.hashFile(module)));
    }

    @Test
    public void aSubmoduleCheckoutLearnsItsSiblingsFromThePomChain() throws Exception {
        // Observed 2026-12-24: nexios-server opened alone — the IDE imported one module, its aggregator sits in
        // modules_parent/ and the siblings under modules/. The lock must still name the siblings, and the POM
        // chain says where they are: the module's <parent> relativePath leads to the aggregator, whose
        // <modules> list — relative to the aggregator's directory — names them.
        Path server = temporary.newFolder("nexios-server").toPath().toAbsolutePath().normalize();
        Path aggregator = Files.createDirectories(server.resolve("modules_parent"));
        Path api = Files.createDirectories(server.resolve("modules").resolve("api"));
        Files.writeString(server.resolve("pom.xml"),
                "<project><parent><relativePath>modules_parent/pom.xml</relativePath></parent>"
                        + "<artifactId>nexios-server</artifactId></project>\n");
        Files.writeString(aggregator.resolve("pom.xml"),
                "<project><artifactId>nexios-app</artifactId><modules>"
                        + "<module>../pom.xml</module><module>../modules/api</module></modules></project>\n");
        Files.writeString(api.resolve("pom.xml"),
                "<project><artifactId>nexios-api</artifactId></project>\n");

        assertEquals("the reactor is the aggregator's <modules>, relative to the aggregator's directory",
                Map.of("nexios-server", server, "nexios-app", aggregator, "nexios-api", api),
                ClasspathLock.reactorModules(server));

        String apiJar = "/home/u/.m2/repository/com/hrg/ucc/nexios-api/1.0-SNAPSHOT/nexios-api-1.0-SNAPSHOT.jar";
        assertEquals("the sibling jar leaves as the sibling's build output, root-relative",
                List.of("modules/api/target/classes"),
                ClasspathLock.lines(server, List.of(apiJar), server, ClasspathLock.reactorModules(server)));
    }

    @Test
    public void thePomPropertyOverridesSiblingsToCoordinates() throws Exception {
        // The default can be overridden per module: jcodebuddy.classpath-lock.siblings=coordinate in the module's
        // or an inherited POM's <properties> makes in-project deps leave the lock as coordinates like every
        // other dependency — the shape a runner that installs the reactor itself expects.
        Path server = temporary.newFolder("server").toPath().toAbsolutePath().normalize();
        Path aggregator = Files.createDirectories(server.resolve("modules_parent"));
        Path api = Files.createDirectories(server.resolve("modules").resolve("api"));
        String property = "<properties><jcodebuddy.classpath-lock.siblings>coordinate</jcodebuddy.classpath-lock.siblings></properties>";
        Files.writeString(aggregator.resolve("pom.xml"),
                "<project><groupId>com.hrg.ucc</groupId><version>1.0-SNAPSHOT</version>"
                        + "<artifactId>nexios-app</artifactId><modules>"
                        + "<module>../modules/api</module></modules></project>\n");
        Files.writeString(server.resolve("pom.xml"),
                "<project><parent><relativePath>modules_parent/pom.xml</relativePath></parent>"
                        + "<artifactId>nexios-server</artifactId>" + property + "</project>\n");
        Files.writeString(api.resolve("pom.xml"),
                "<project><parent><relativePath>../../pom.xml</relativePath></parent>"
                        + "<artifactId>nexios-api</artifactId></project>\n");
        assertEquals("the property is read from the module's POM", ClasspathLock.Siblings.COORDINATE,
                ClasspathLock.siblings(server));

        String apiJar = "/home/u/.m2/repository/com/hrg/ucc/nexios-api/1.0-SNAPSHOT/nexios-api-1.0-SNAPSHOT.jar";
        assertEquals("the sibling jar stays a coordinate, like every other dependency",
                List.of("com.hrg.ucc:nexios-api:1.0-SNAPSHOT"),
                ClasspathLock.lines(server, List.of(apiJar), server, ClasspathLock.reactorModules(server),
                        ClasspathLock.Siblings.COORDINATE));

        // A sibling on the classpath as a build output directory leaves as the coordinate its POM declares,
        // the groupId and version inherited from the parent chain when its own POM does not name them.
        assertEquals("com.hrg.ucc:nexios-api:1.0-SNAPSHOT", ClasspathLock.moduleCoordinate(api));
        assertEquals(List.of("com.hrg.ucc:nexios-api:1.0-SNAPSHOT"),
                ClasspathLock.lines(server, List.of(api.resolve("target").resolve("classes").toString()), server,
                        Map.of(), ClasspathLock.Siblings.COORDINATE));

        // The default keeps the reference form, and a property the module inherits overrides too.
        assertEquals("without the property the sibling output is a reference",
                List.of("modules/api/target/classes"),
                ClasspathLock.lines(server, List.of(api.resolve("target").resolve("classes").toString()), server,
                        Map.of()));
        Files.writeString(server.resolve("pom.xml"),
                "<project><parent><relativePath>modules_parent/pom.xml</relativePath></parent>"
                        + "<artifactId>nexios-server</artifactId></project>\n");
        assertEquals(ClasspathLock.Siblings.REFERENCE, ClasspathLock.siblings(server));
        Files.writeString(aggregator.resolve("pom.xml"),
                "<project><groupId>com.hrg.ucc</groupId><version>1.0-SNAPSHOT</version>"
                        + "<artifactId>nexios-app</artifactId><modules>"
                        + "<module>../modules/api</module></modules>" + property + "</project>\n");
        assertEquals("a property the module inherits overrides too", ClasspathLock.Siblings.COORDINATE,
                ClasspathLock.siblings(server));
    }
}
