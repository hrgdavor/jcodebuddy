// {@link com.codebuddy.merge.ConflictSignatureTest} Tests for conflict identity.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The signature is what lets a recorded decision be replayed safely, so it must
 * be stable under irrelevant churn and different whenever the disagreement
 * actually differs.
 */
class ConflictSignatureTest {

    @Test
    @DisplayName("is stable under whitespace and formatting churn")
    void stableUnderFormattingChurn() {
        Conflict compact = new Conflict(ConflictType.IMPORT_ADD, "A.java",
            "same", "base", "int x=1;", "int y=2;");
        Conflict reformatted = new Conflict(ConflictType.IMPORT_ADD, "A.java",
            "same", "base", "  int   x = 1;  ", "int y = 2;");

        assertEquals(ConflictSignature.of(compact), ConflictSignature.of(reformatted),
            "reindenting a conflict must not invalidate a recorded decision");
    }

    @Test
    @DisplayName("a CRLF checkout and an LF checkout have the same signature")
    void stableAcrossLineEndings() {
        Conflict lf = new Conflict(ConflictType.IMPORT_ADD, "A.java",
            "same", "base", "int x = 1;\nreturn x;", "int y = 2;");
        Conflict crlf = new Conflict(ConflictType.IMPORT_ADD, "A.java",
            "same", "base", "int x = 1;\r\nreturn x;", "int y = 2;");
        Conflict cr = new Conflict(ConflictType.IMPORT_ADD, "A.java",
            "same", "base", "int x = 1;\rreturn x;", "int y = 2;");

        assertEquals(ConflictSignature.of(lf), ConflictSignature.of(crlf));
        assertEquals(ConflictSignature.of(lf), ConflictSignature.of(cr));
    }

    @Test
    @DisplayName("ignores blank lines")
    void ignoresBlankLines() {
        Conflict sparse = new Conflict(ConflictType.IMPORT_ADD, "A.java",
            "same", "base", "int x = 1;", "int y = 2;");
        Conflict padded = new Conflict(ConflictType.IMPORT_ADD, "A.java",
            "same", "base", "\n\nint x = 1;\n\n", "\nint y = 2;\n");

        assertEquals(ConflictSignature.of(sparse), ConflictSignature.of(padded));
    }

    @Test
    @DisplayName("differs when the conflict type differs")
    void differsByType() {
        Conflict imports = new Conflict(ConflictType.IMPORT_ADD, "A.java",
            "d", "base", "int x = 1;", "int y = 2;");
        Conflict constants = new Conflict(ConflictType.CONSTANT_ADD, "A.java",
            "d", "base", "int x = 1;", "int y = 2;");

        assertNotEquals(ConflictSignature.of(imports), ConflictSignature.of(constants));
    }

    @Test
    @DisplayName("differs when the file differs")
    void differsByFile() {
        Conflict inA = new Conflict(ConflictType.IMPORT_ADD, "A.java",
            "d", "base", "int x = 1;", "int y = 2;");
        Conflict inB = new Conflict(ConflictType.IMPORT_ADD, "B.java",
            "d", "base", "int x = 1;", "int y = 2;");

        assertNotEquals(ConflictSignature.of(inA), ConflictSignature.of(inB),
            "decisions must not leak between files");
    }

    @Test
    @DisplayName("differs when the disagreement differs")
    void differsByContent() {
        Conflict one = new Conflict(ConflictType.IMPORT_ADD, "A.java",
            "d", "base", "import a.A;", "import b.B;");
        Conflict two = new Conflict(ConflictType.IMPORT_ADD, "A.java",
            "d", "base", "import c.C;", "import d.D;");

        assertNotEquals(ConflictSignature.of(one), ConflictSignature.of(two));
    }

    @Test
    @DisplayName("normalises Windows separators in the file path")
    void normalisesPathSeparators() {
        Conflict windows = new Conflict(ConflictType.IMPORT_ADD, "src\\main\\A.java",
            "d", "base", "int x = 1;", "int y = 2;");

        ConflictSignature signature = ConflictSignature.of(windows);

        assertEquals("src/main/A.java", signature.filePath());
        assertFalse(signature.filePath().contains("\\"));
    }

    @Test
    @DisplayName("produces a filesystem-safe file name")
    void producesSafeFileName() {
        ConflictSignature signature =
            ConflictSignature.of(ConflictFixtures.sample(ConflictType.IMPORT_ADD));

        String fileName = signature.toFileName();
        assertTrue(fileName.startsWith("v2-import_add-"), "was " + fileName);
        assertTrue(fileName.matches("v2-[a-z_]+-[0-9a-f]{16}"),
            "the name must be usable as a file name: " + fileName);
    }

    @Test
    @DisplayName("handles missing content without failing")
    void handlesMissingContent() {
        ConflictSignature signature = ConflictSignature.of(
            new Conflict(ConflictType.IMPORT_ADD, null, null, null, null, null));

        assertTrue(signature.contentHash().matches("[0-9a-f]{16}"),
            "a missing side still hashes to the one 16-hex content identity: " + signature.contentHash());
        assertEquals("<unknown>", signature.filePath());
    }

    @Test
    @DisplayName("uses the library-produced WyHash goldens, not a local hash")
    void usesTheRepositoryWyHashIdentity() {
        assertEquals("775e9cc0de7360a1", ContentIdentity.hash("line1\nline2\n"));
        assertEquals("28d2053309d28531", ContentIdentity.hash("a"));
        assertEquals("0409638ee2bde459", ContentIdentity.hash(""));
    }

    @Test
    @DisplayName("main sources carry no MessageDigest content-hash implementation")
    void noSecondContentHashImplementation() throws Exception {
        try (Stream<Path> files = Files.walk(Path.of("src", "main", "java"))) {
            List<String> offenders = files
                .filter(path -> path.toString().endsWith(".java"))
                .filter(path -> {
                    try {
                        String source = Files.readString(path);
                        return source.contains("import java.security.MessageDigest")
                            || source.contains("MessageDigest.getInstance(")
                            || source.contains("java.util.zip.CRC32");
                    } catch (java.io.IOException failure) {
                        throw new java.io.UncheckedIOException(failure);
                    }
                })
                .map(Path::toString)
                .toList();
            assertEquals(List.of(), offenders,
                "content hashes go through the shared WyHash identity, never a second digest");
        }
    }

    @Test
    @DisplayName("normalisation strips indentation, collapses spacing and drops blank lines")
    void normalisesContent() {
        assertEquals("int x=1;\nreturn x;\n",
            ConflictSignature.normalise("  int x = 1;  \n\n    return   x;\n"));
    }
}
