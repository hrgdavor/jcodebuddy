package com.codebuddy.merge;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The repository's merge configuration: {@code merge-config.json} declares folder sets and their
 * handling, and its absence is a valid state. The tests hold the shape to its contract — a set
 * must declare a handling and prefixes, a prefix belongs to one set only, and every refusal names
 * the file and the set it came from.
 */
class MergeConfigTest {

    @TempDir
    Path tempDir;

    private static final String VALID = """
            {
              "generated": {
                "handling": "rebuild",
                "prefixes": ["src/generated"],
                "regenerate": "mvnd -f modules_parent/pom.xml compile -Pgenerate-code"
              },
              "docs": {
                "handling": "compare-only",
                "prefixes": ["doc/", "docs/readme"]
              }
            }
            """;

    @Test
    @DisplayName("a valid config declares its sets, prefixes normalized, commands stripped")
    void validConfigDeclaresItsSets() throws IOException {
        MergeConfig config = MergeConfig.parse(VALID, "merge-config.json");

        assertEquals(2, config.sets().size());
        MergeConfig.FolderSet generated = config.sets().get(0);
        assertEquals("generated", generated.name());
        assertEquals(MergeConfig.HANDLING_REBUILD, generated.handling());
        assertTrue(generated.isRebuild());
        assertEquals(List.of("src/generated/"), generated.prefixes(),
            "a prefix without its trailing slash gains one: matching is a directory, not a name prefix");
        assertEquals("mvnd -f modules_parent/pom.xml compile -Pgenerate-code", generated.regenerate());
        MergeConfig.FolderSet docs = config.sets().get(1);
        assertEquals(MergeConfig.HANDLING_COMPARE_ONLY, docs.handling());
        assertTrue(docs.isCompareOnly());
        assertEquals(List.of("doc/", "docs/readme/"), docs.prefixes());
        assertNull(docs.regenerate(), "a compare-only set carries no command");

        assertEquals(List.of("src/generated/"), config.prefixesFor(MergeConfig.HANDLING_REBUILD));
        assertEquals(List.of("doc/", "docs/readme/"), config.prefixesFor(MergeConfig.HANDLING_COMPARE_ONLY));
        assertEquals(MergeConfig.CONFLICT_SIDE_THEIRS, generated.conflictedDefault(),
            "a set that declares no conflictedDefault resolves to theirs");
    }

    @Test
    @DisplayName("conflictedDefault names the precondition side; ours is the keep-mine setup")
    void conflictedDefaultNamesThePreconditionSide() {
        MergeConfig declared = MergeConfig.parse("""
                {"generated": {"handling": "rebuild", "prefixes": ["src/generated"],
                  "regenerate": "echo one", "conflictedDefault": "ours"}}
                """, "merge-config.json");
        assertEquals(MergeConfig.CONFLICT_SIDE_OURS,
            declared.sets().get(0).conflictedDefault(),
            "the setup the ask names: keep mine for conflicted generated");
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
            () -> MergeConfig.parse("""
                    {"generated": {"handling": "rebuild", "prefixes": ["src/generated"],
                      "regenerate": "echo one", "conflictedDefault": "whichever"}}
                    """, "merge-config.json"));
        assertTrue(refused.getMessage().contains("conflictedDefault"), refused.getMessage());
        assertTrue(refused.getMessage().contains("theirs"), refused.getMessage());
    }

    @Test
    @DisplayName("prefixes are normalized the way matching reads them")
    void prefixesNormalize() {
        assertEquals("src/generated/", MergeConfig.normalizePrefix("src/generated"));
        assertEquals("src/generated/", MergeConfig.normalizePrefix("src/generated/"));
        assertEquals("src/generated/", MergeConfig.normalizePrefix("./src/generated"));
        assertEquals("src/generated/", MergeConfig.normalizePrefix("src\\generated"));
        assertEquals("src/generated/", MergeConfig.normalizePrefix("  src/generated  "));
    }

    @Test
    @DisplayName("a missing config file is an empty config, not an error")
    void missingConfigFileIsEmpty() throws IOException {
        MergeConfig config = MergeConfig.load(tempDir);
        assertTrue(config.sets().isEmpty());
        assertEquals(List.of(), config.prefixesFor(MergeConfig.HANDLING_REBUILD));
    }

    @Test
    @DisplayName("the repository root's own file is the one loaded")
    void loadReadsTheRootsFile() throws IOException {
        Files.writeString(tempDir.resolve(MergeConfig.FILE_NAME), VALID);
        assertEquals(2, MergeConfig.load(tempDir).sets().size());
    }

    @Test
    @DisplayName("a malformed config refuses by name, never degrades silently")
    void malformedConfigsRefuse() {
        assertRefuses("not json", "merge-config.json");
        assertRefuses("[]", "merge-config.json");
        assertRefuses("{}", "merge-config.json is empty");
        // A set without a handling, with an unknown handling, with empty or bad prefixes, with an
        // unknown field, with a blank command, and a prefix claimed by two sets.
        assertRefuses("{\"a\": {\"prefixes\": [\"x/\"]}}", "must declare a handling");
        assertRefuses("{\"a\": {\"handling\": \"ignore\", \"prefixes\": [\"x/\"]}}", "must declare a handling");
        assertRefuses("{\"a\": {\"handling\": \"rebuild\", \"prefixes\": []}}", "non-empty 'prefixes'");
        assertRefuses("{\"a\": {\"handling\": \"rebuild\"}}", "non-empty 'prefixes'");
        assertRefuses("{\"a\": {\"handling\": \"rebuild\", \"prefixes\": [\"\"]}}", "not a non-empty string");
        assertRefuses("{\"a\": {\"handling\": \"rebuild\", \"prefixes\": [\"x/\"], \"glob\": \"*\"}}",
            "unknown field 'glob'");
        assertRefuses("{\"a\": {\"handling\": \"rebuild\", \"prefixes\": [\"x/\"], \"regenerate\": \"  \"}}",
            "blank 'regenerate'");
        assertRefuses("{\"a\": {\"handling\": \"rebuild\", \"prefixes\": [\"x/\"]}, "
            + "\"b\": {\"handling\": \"compare-only\", \"prefixes\": [\"x/\"]}}",
            "one prefix, one set");
        assertRefuses("{\"a\": \"rebuild\"}", "must be an object");
    }

    @Test
    @DisplayName("a prefix claimed twice — even by the same set — refuses by the same rule")
    void aPrefixIsClaimedOnce() {
        IllegalArgumentException failure = assertRefuses(
            "{\"a\": {\"handling\": \"rebuild\", \"prefixes\": [\"x/\", \"x/\"]}}",
            "one prefix, one set");
        assertTrue(failure.getMessage().contains("'a' and 'a'"),
            "the refusal names both claims, even when they are the same set: " + failure.getMessage());
    }

    @Test
    @DisplayName("the reserved 'scripts' key declares structure scripts beside the folder sets")
    void scriptsSectionDeclares() {
        MergeConfig config = MergeConfig.parse("""
            {
              "generated": {"handling": "rebuild", "prefixes": ["src/generated"]},
              "scripts": {
                "roles": {
                  "file": "src\\\\main\\\\java\\\\com\\\\example\\\\sample\\\\SampleService.java",
                  "run": "  tools/merge-scripts/role-structure.js  "
                }
              }
            }
            """, "merge-config.json");
        assertEquals(1, config.sets().size(), "the folder set still parses beside the scripts");
        assertEquals(1, config.scripts().size());
        MergeConfig.ScriptDecl roles = config.scripts().get(0);
        assertEquals("roles", roles.name());
        assertEquals("src/main/java/com/example/sample/SampleService.java", roles.file(),
            "a script path normalizes like a prefix — but gains NO trailing slash: it names a file");
        assertEquals("tools/merge-scripts/role-structure.js", roles.run(), "the command is stripped");
    }

    @Test
    @DisplayName("a script matches its exact file, or the folder its prefix names")
    void scriptMatching() {
        MergeConfig.ScriptDecl exact = new MergeConfig.ScriptDecl("roles", "src/SampleService.java", "x.js");
        assertTrue(exact.matches("src/SampleService.java"));
        assertTrue(exact.matches("src\\SampleService.java"), "the report's path may carry backslashes");
        assertFalse(exact.matches("src/other/SampleService.java"), "an exact file matches only itself");
        assertFalse(exact.matches(null));
        MergeConfig.ScriptDecl folder = new MergeConfig.ScriptDecl("roles", "src/role/", "x.js");
        assertTrue(folder.matches("src/role/SampleService.java"));
        assertFalse(folder.matches("src/roleman/SampleService.java"), "a prefix is a folder, not a name");
    }

    @Test
    @DisplayName("scriptFor answers the first script that reads a path, and null when none does")
    void scriptFor() {
        MergeConfig config = MergeConfig.parse("""
            {
              "scripts": {
                "first": {"file": "src/role/", "run": "a.js"},
                "second": {"file": "src/other/X.java", "run": "b.js"}
              }
            }
            """, "merge-config.json");
        assertEquals("first", config.scriptFor("src/role/SampleService.java").name());
        assertEquals("second", config.scriptFor("src/other/X.java").name());
        assertNull(config.scriptFor("src/unlisted/Y.java"));
        assertNull(MergeConfig.empty().scriptFor("anything"));
    }

    @Test
    @DisplayName("an empty scripts object declares nothing, and the config still parses")
    void emptyScriptsDeclaresNothing() {
        MergeConfig config = MergeConfig.parse("{\"scripts\": {}}", "merge-config.json");
        assertTrue(config.scripts().isEmpty());
        assertTrue(config.sets().isEmpty());
    }

    @Test
    @DisplayName("a malformed script declaration refuses by name")
    void malformedScriptsRefuse() {
        assertRefuses("{\"scripts\": \"x\"}", "'scripts' must be an object");
        assertRefuses("{\"scripts\": {\"a\": \"x.js\"}}", "must be an object with file, run");
        assertRefuses("{\"scripts\": {\"a\": {\"file\": \"x.java\"}}}", "non-empty 'run'");
        assertRefuses("{\"scripts\": {\"a\": {\"run\": \"x.js\"}}}", "non-empty 'file'");
        assertRefuses("{\"scripts\": {\"a\": {\"file\": \"  \", \"run\": \"x.js\"}}}", "non-empty 'file'");
        assertRefuses("{\"scripts\": {\"a\": {\"file\": \"x.java\", \"run\": \"x.js\", \"why\": \"y\"}}}",
            "unknown field 'why'");
    }

    private IllegalArgumentException assertRefuses(String json, String expectedInMessage) {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
            () -> MergeConfig.parse(json, "merge-config.json"));
        assertTrue(failure.getMessage().contains(expectedInMessage),
            "the refusal names what it refused (" + expectedInMessage + "): " + failure.getMessage());
        assertTrue(failure.getMessage().contains("merge-config.json"),
            "the refusal names the file: " + failure.getMessage());
        return failure;
    }
}