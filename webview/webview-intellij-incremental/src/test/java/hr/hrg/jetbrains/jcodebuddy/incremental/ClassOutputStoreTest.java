package hr.hrg.jetbrains.jcodebuddy.incremental;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * The output stamps and the class count: what the external-change detector compares between passes, and
 * what Diagnose reports. Both are pure file-system queries — the store instance behind them needs no
 * service, and a null one is the honest minimum for that.
 */
public class ClassOutputStoreTest {

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    private final ClassOutputStore store = new ClassOutputStore(null);

    @Test
    public void outputSignatureIsAbsentForAMissingDirectory() {
        assertEquals("absent", ClassOutputStore.outputSignature(
                temporary.getRoot().toPath().resolve("nowhere")));
    }

    @Test
    public void outputSignatureCountsClassFilesAndIgnoresTheRest() throws Exception {
        Path output = temporary.newFolder("out").toPath();
        assertEquals("an empty output directory is zero classes at time zero",
                "0|0", ClassOutputStore.outputSignature(output));

        Files.writeString(output.resolve("A.class"), "x");
        Files.writeString(output.resolve("notes.txt"), "x");
        Files.createDirectories(output.resolve("pkg"));
        Files.writeString(output.resolve("pkg").resolve("B.class"), "xx");

        String signature = ClassOutputStore.outputSignature(output);
        assertTrue("the count comes first: " + signature, signature.startsWith("2|"));
        assertEquals(2, store.classFileCount(output));
        assertEquals(0, store.classFileCount(output.resolve("nowhere")));
        assertEquals(0, store.classFileCount(null));
    }
}