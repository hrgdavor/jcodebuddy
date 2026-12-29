// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jcodebuddy.compile;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The ledger's two hard claims: the checksum is checkout-independent, and a class file's references are read from
 * what the compiler resolved (including the body-only references a source graph keeps missing).
 */
class CompiledLedgerTest {

    @TempDir
    Path temp;

    private Path compile(String name, String source) throws IOException {
        Path src = temp.resolve("src").resolve(name.replace('.', '/') + ".java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, source, StandardCharsets.UTF_8);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        Assertions.assertNotNull(compiler, "a JDK is required for this test");
        Path out = temp.resolve("classes");
        Files.createDirectories(out);
        int status = compiler.run(null, null, null, "-d", out.toString(), "-classpath", out.toString(), src.toString());
        Assertions.assertEquals(0, status, "fixture must compile: " + name);
        return out.resolve(name.replace('.', '/') + ".class");
    }

    @Test
    void referencesComeFromTheConstantPoolIncludingBodyOnlyUses() throws Exception {
        Path target = compile("demo.Target", "package demo;\npublic final class Target {\n  public static int X = 1;\n}\n");
        Assertions.assertTrue(Files.isRegularFile(target));
        Path uses = compile("demo.Uses", "package demo;\n"
                + "import java.util.List;\n"
                + "public final class Uses {\n"
                + "  public int x(List<String> items) {\n"
                + "    Object[] all = new Object[] { Target.class };\n"
                + "    return Target.X + all.length;\n"
                + "  }\n"
                + "}\n");

        CompiledLedger.ClassFacts facts = CompiledLedger.facts(uses);

        Assertions.assertEquals("demo.Uses", facts.fqn());
        Assertions.assertTrue(facts.references().contains("demo.Target"),
                "a type used only in a body is a reference: " + facts.references());
        Assertions.assertTrue(facts.references().contains("java.lang.Object"),
                "descriptors and JDK types are read from the same pool: " + facts.references());
        Assertions.assertFalse(facts.references().contains("demo.Uses"), "the class itself is not its own reference");
    }

    @Test
    void entriesCarryPathChecksumStatusClassesAndReferences() throws Exception {
        compile("demo.Target", "package demo;\npublic final class Target {}\n");
        Path classes = temp.resolve("classes");
        String path = "src/main/java/demo/Uses.java";
        Path source = temp.resolve(path);
        Files.createDirectories(source.getParent());
        Files.writeString(source, "package demo;\npublic final class Uses { Object x() { return Target.class; } }\n");
        // The class of this file was compiled earlier from another path; the entry only needs the class facts.
        Path classFile = classes.resolve("demo/Target.class");

        java.util.Map<String, java.util.List<CompiledLedger.ClassFacts>> factsBySource = new java.util.LinkedHashMap<>();
        factsBySource.put(path, java.util.List.of(CompiledLedger.facts(classFile)));
        java.util.Map<String, Integer> errors = new java.util.LinkedHashMap<>();
        errors.put(path, 0);
        java.util.Map<String, String> checksums = new java.util.LinkedHashMap<>();
        checksums.put(path, "0123456789abcdef");

        java.util.List<CompiledLedger.Entry> entries = CompiledLedger.entries(temp, factsBySource, errors,
                checksums);
        Assertions.assertEquals(1, entries.size());
        CompiledLedger.Entry entry = entries.get(0);
        Assertions.assertEquals(path, entry.path());
        Assertions.assertEquals("0123456789abcdef", entry.checksum(),
                "the caller owns hashing: the engine's WyHash is passed in, not recomputed here");
        Assertions.assertEquals("compiled", entry.status());
        Assertions.assertEquals(java.util.List.of("demo.Target"), entry.classes());

        Path ledger = temp.resolve("compiled/ledger.json");
        CompiledLedger.write(ledger, "demo", entries, java.util.Map.of("jdk", "test"));
        String json = Files.readString(ledger);
        Assertions.assertTrue(json.contains("\"module\": \"demo\""), json);
        Assertions.assertTrue(json.contains("\"checksum\": \"" + entry.checksum() + "\""), json);
        Assertions.assertTrue(json.contains("\"status\": \"compiled\""), json);
    }
}
