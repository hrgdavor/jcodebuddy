package hr.hrg.jetbrains.jcodebuddy.incremental;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

/**
 * The fact-reading half of the compiler-level report: the class file major version comes from the file's own
 * bytes — the big-endian pair at offset 6 — and an output that holds no class file yet samples as null, so the
 * report never compares against nothing. The level itself is read by {@link PomCompilerLevel} and formatted by
 * {@code IncrementalBuildService.describeCompilerLevel}; the feature-to-major mapping is tested in the compile
 * module, where ECJ's own bytecode output pins it.
 */
public class DiagnoseToolTest {

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void theMajorVersionIsTheBigEndianPairAtOffsetSix() throws Exception {
        Path classFile = temporary.newFolder().toPath().resolve("Demo.class");
        // A real class file starts CAFEBABE, then the minor version, then the major — 65 is Java 21.
        Files.write(classFile, new byte[] {
                (byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE,
                0, 0,
                0, 65,
                0, 0});
        assertEquals(65, DiagnoseTool.classFileMajor(classFile));
    }

    @Test
    public void theSamplerReadsTheFirstClassFileItFindsInTheOutput() throws Exception {
        Path output = temporary.newFolder().toPath();
        Path nested = output.resolve("com").resolve("hrg");
        Files.createDirectories(nested);
        Files.write(nested.resolve("Demo.class"), new byte[] {
                (byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE,
                0, 0,
                0, 61,
                0, 0});
        assertEquals(Integer.valueOf(61), DiagnoseTool.sampleClassFileMajor(output));
    }

    @Test
    public void anOutputWithNoClassFileSamplesAsNull() throws Exception {
        Path output = temporary.newFolder().toPath();
        Files.writeString(output.resolve("notes.txt"), "not a class");
        assertNull("an output without a class file samples as null, never as a version",
                DiagnoseTool.sampleClassFileMajor(output));
        assertNull("a missing output samples as null",
                DiagnoseTool.sampleClassFileMajor(output.resolve("absent")));
    }

    @Test
    public void aFileTooShortToHoldAMajorVersionIsNotAClassFile() throws Exception {
        Path shortFile = temporary.newFolder().toPath().resolve("Truncated.class");
        Files.write(shortFile, new byte[] {1, 2, 3});
        try {
            DiagnoseTool.classFileMajor(shortFile);
            fail("a file shorter than the class file header must not report a version");
        } catch (IOException expected) {
            // The report's contract: an unreadable or malformed sample is an error, never a silent zero.
        }
    }
}