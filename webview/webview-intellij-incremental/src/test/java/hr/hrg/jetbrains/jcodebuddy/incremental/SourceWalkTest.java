package hr.hrg.jetbrains.jcodebuddy.incremental;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * The source walk every compile pass starts from: only .java regular files, absolute and normalized,
 * in sorted order — the order in which the compilers and the hash ledger see files.
 */
public class SourceWalkTest {

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void javaFilesWalksRecursivelyAndFiltersToJavaRegularFiles() throws Exception {
        Path root = temporary.newFolder("src").toPath();
        Path nested = Files.createDirectories(root.resolve("p").resolve("q"));
        Files.writeString(root.resolve("B.java"), "");
        Files.writeString(nested.resolve("A.java"), "");
        Files.writeString(root.resolve("notes.txt"), "");
        Files.createDirectories(nested.resolve("C.java")); // a directory named like a source is not a source

        Set<Path> files = IncrementalBuildService.javaFiles(root);
        assertEquals(2, files.size());
        assertTrue(files.contains(nested.resolve("A.java").toAbsolutePath().normalize()));
        assertTrue(files.contains(root.resolve("B.java").toAbsolutePath().normalize()));

        // The walk is sorted: the set's iteration order is the order files are compiled in.
        List<Path> asIterated = new ArrayList<>(files);
        List<Path> sorted = new ArrayList<>(asIterated);
        sorted.sort(Path::compareTo);
        assertEquals(sorted, asIterated);
    }

    @Test
    public void javaFilesOfAMissingRootIsEmpty() {
        assertTrue(IncrementalBuildService.javaFiles(
                temporary.getRoot().toPath().resolve("nowhere")).isEmpty());
    }
}