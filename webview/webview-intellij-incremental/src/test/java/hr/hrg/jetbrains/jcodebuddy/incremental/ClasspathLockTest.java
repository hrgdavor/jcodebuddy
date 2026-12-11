package hr.hrg.jetbrains.jcodebuddy.incremental;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.assertEquals;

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
}
