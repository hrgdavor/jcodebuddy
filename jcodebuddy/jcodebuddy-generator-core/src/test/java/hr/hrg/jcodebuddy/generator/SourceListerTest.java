package hr.hrg.jcodebuddy.generator;

import hr.hrg.jcodebuddy.watch.FsMetaDaemonDiscovery;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The one lister's rules, asserted where they are easy to get silently wrong.
 *
 * <p>This class carries two sets of statements. The first is what {@code SourceFiles} held when it was
 * devrig's walker: the order is stable, build output and metadata are skipped, and patterns are git's
 * {@code wildmatch} (DEC-051). The second is ported from {@code scripts/lib/file-walk}'s tests — DEC-044
 * named them as exactly the shared statement of the ignore rule, and P0 of the central-source-access plan
 * is the moment the Java side was written against them. Two statements did not transfer, and the omission
 * is recorded rather than silent: the JS side's extension filter is case-insensitive (it kept {@code b.MD}
 * for {@code .md}), while this side's pattern face is git's case-sensitive wildmatch, which the artifact's
 * conformance vectors pin; and the JS side answers one path's ignore verdict directly ({@code isIgnored}),
 * a question the artifact's own conformance vectors already pin for every port, so the lister's faces are
 * the walk.</p>
 *
 * <p>The agreement test is the statement the plan asks for: one tree on which the ten walkers used to
 * disagree, and the single answer they now share.</p>
 *
 * <p>The filtering-format directive (maintainer, 2026-12-12 — "all path filtering must use the gitignore
 * format the fsmeta uses, no Java-specific or globs allowed", and "fsmeta has a java library that serves to
 * provide this filtering") added statement groups here beyond the ported vectors: the fixed exclusions come
 * from the fs-meta library's scan options rather than a Java-side name list, and the fallback is the
 * library's own {@code FsMetaScanner.scan} (and hold in a tree with no {@code .gitignore} at all); the Java
 * face is the {@code *.java} pattern rather than a suffix check; and the no-daemon fallback must warn — once
 * per episode, saying what to start — while the open seam answers "no view, and why" instead of throwing.
 * The daemon-side statements — the seeded list, event maintenance, agreement with the scan — live in
 * {@code SourceListerDaemonTest}, opt-in on {@code FSMETA_BIN} exactly like the watch module's daemon
 * tests.</p>
 */
class SourceListerTest {

    @TempDir
    Path root;

    // ---------- the vectors SourceFiles carried ----------

    @Test
    void findsEveryJavaFileSortedByPath() throws IOException {
        write("z/Last.java", "class Z {}\n");
        write("a/First.java", "class A {}\n");
        write("Middle.java", "class M {}\n");
        write("notes.txt", "not java\n");

        List<Path> files = SourceLister.javaFiles(root);

        assertEquals(List.of("Middle.java", "a/First.java", "z/Last.java"), relativeNames(files));
        // Sorted by path string, so an upper-case name sorts before a lower-case directory: the point is
        // that it is a total order that does not change between runs, not which order it is.
        assertEquals(files, SourceLister.javaFiles(root));
    }

    @Test
    void skipsBuildOutputMetadataGitAndToolState() throws IOException {
        write("src/Kept.java", "class Kept {}\n");
        write("target/Generated.java", "class Generated {}\n");
        write(".jcodebuddy/metadata/Cached.java", "class Cached {}\n");
        write(".git/hooks/Hook.java", "class Hook {}\n");
        // .kilo/worktrees holds a full nested checkout of the tree (plan.dsflash § 4.1/S2, GR-6): a walk
        // that entered it would report the same sources twice — EnumConstantOrderCli's hand-kept skip
        // list existed for exactly this. This tree carries no .gitignore, so every exclusion below comes
        // from the scan options the lister carries — the fs-meta library's mechanism, not a name list.
        write(".kilo/worktrees/copy/Deep.java", "class Deep {}\n");

        assertEquals(List.of("src/Kept.java"), relativeNames(SourceLister.javaFiles(root)));
    }

    @Test
    void aFileIsNotASourceRoot() throws IOException {
        Path file = write("Sample.java", "class Sample {}\n");

        // Returning an empty list would hide the mistake behind "nothing to do".
        assertThrows(IllegalArgumentException.class, () -> SourceLister.javaFiles(file));
        assertThrows(IllegalArgumentException.class, () -> SourceLister.javaFiles(null));
        assertThrows(IllegalArgumentException.class, () -> SourceLister.javaFiles(root.resolve("missing")));
    }

    @Test
    void aStarStopsAtASeparatorButAnUnanchoredPatternTriesEveryDepth() throws IOException {
        write("Root.java", "class Root {}\n");
        write("a/Nested.java", "class Nested {}\n");

        // A pattern with no separator is a basename at any depth in wildmatch; the leading slash is
        // what restricts it to the root. `a/*.java` keeps the star inside one directory.
        assertEquals(List.of("Root.java", "a/Nested.java"),
                relativeNames(SourceLister.javaFiles(root, "*.java")));
        assertEquals(List.of("Root.java"),
                relativeNames(SourceLister.javaFiles(root, "/*.java")));
        assertEquals(List.of("a/Nested.java"),
                relativeNames(SourceLister.javaFiles(root, "a/*.java")));
    }

    @Test
    void aLeadingDoubleStarAlsoCoversTheRoot() throws IOException {
        write("RootController.java", "class RootController {}\n");
        write("a/NestedController.java", "class NestedController {}\n");
        write("a/Service.java", "class Service {}\n");

        // `**/` is zero or more directories, so it covers the root too. A bare `*Controller.java` is
        // also both, because a pattern with no separator is tried at every depth.
        assertEquals(List.of("RootController.java", "a/NestedController.java"),
                relativeNames(SourceLister.javaFiles(root, "*Controller.java")));
        assertEquals(List.of("RootController.java"),
                relativeNames(SourceLister.javaFiles(root, "/*Controller.java")));
        assertEquals(List.of("RootController.java", "a/NestedController.java"),
                relativeNames(SourceLister.javaFiles(root, "**/*Controller.java")));
    }

    @Test
    void refusesAnEmptyPattern() {
        assertThrows(IllegalArgumentException.class, () -> SourceLister.javaFiles(root, (String) null));
        assertThrows(IllegalArgumentException.class, () -> SourceLister.javaFiles(root, ""));
        assertThrows(IllegalArgumentException.class, () -> SourceLister.files(root, (String[]) null));
    }

    @Test
    void theJavaFaceIsAGitignorePatternNotASuffixCheck() throws IOException {
        // "No Java-specific filtering": the .java face is the *.java pattern of the same gitignore format
        // as every other decision — git's case-sensitive wildmatch, not a code-side suffix check.
        write("A.java", "class A {}");
        write("B.JAVA", "class B {}");
        write("C.java.txt", "x");
        write("src/D.java", "class D {}");

        assertEquals(List.of("A.java", "src/D.java"), relativeNames(SourceLister.javaFiles(root)));
    }

    // ---------- the statements ported from scripts/lib/file-walk ----------

    @Test
    void skipsWhatGitignoreSaysAndDoesNotDescendIntoIt() throws IOException {
        // The case file-walk exists for: the VS Code download in a gitignored directory, the dependency
        // tree with tens of thousands of files. The ignored directory is not entered at all — that is the
        // performance, and it is also git's rule.
        write(".gitignore", "node_modules/\nbuild/\n*.log\n");
        write("README.md", "# hi");
        write("src/A.java", "class A {}");
        write("src/notes.log", "noise");
        write("node_modules/pkg/index.js", "module.exports = 1;");
        write("node_modules/pkg/deep/kept.md", "# would be a link target if we looked inside");
        write("build/out.md", "# generated");

        List<Path> files = SourceLister.files(root);

        assertEquals(List.of(".gitignore", "README.md", "src/A.java"), relativeNames(files));
        assertTrue(files.stream().noneMatch(file -> file.toString().contains("node_modules")),
                "an ignored directory must not be entered, so nothing below it may appear");
    }

    @Test
    void aNestedGitignoreOverridesItsParentAndALaterLineTheEarlierOne() throws IOException {
        // Git's precedence, the two ways it is tripped over: a deeper file wins over a shallower one, and
        // within one file the last matching pattern wins — which is what makes `!README.md` re-include.
        write(".gitignore", "*.md\n!README.md\n");
        write("README.md", "kept by the negation");
        write("other.md", "ignored");
        write("docs/.gitignore", "!notes.md\n");
        write("docs/notes.md", "re-included by the nested file");
        write("docs/other.md", "still ignored");

        assertEquals(List.of("README.md", "docs/notes.md"), relativeNames(SourceLister.files(root, "*.md")));
    }

    @Test
    void aDirectoryRuleNamesTheDirectoryAtAnyDepth() throws IOException {
        // `build/` with no slash matches at any depth — the rule people trip over. The lister's own fixed
        // exclusions are the other half of the same shape: directory names the scan never enters, at any depth.
        write(".gitignore", "build/\n");
        write("build/root.md", "ignored");
        write("module-a/build/x.md", "ignored");
        write("module-a/src/A.md", "kept");

        assertEquals(List.of("module-a/src/A.md"), relativeNames(SourceLister.files(root, "*.md")));
    }

    @Test
    void patternsSelectDuringTheWalkAndAreCaseSensitive() throws IOException {
        // The JS side filtered extensions case-insensitively; this side's pattern face is git's wildmatch,
        // which is case-sensitive on every platform — a deliberate difference the artifact's vectors pin.
        write("a.md", "x");
        write("b.MD", "x");
        write("c.java", "x");
        write("d.json", "x");

        assertEquals(List.of("a.md"), relativeNames(SourceLister.files(root, "*.md")));
        assertEquals(List.of("a.md", "b.MD"), relativeNames(SourceLister.files(root, "*.md", "*.MD")));
    }

    @Test
    void aSymlinkIsNeitherEnteredNorListed() throws IOException {
        Path outside = Files.createTempDirectory(root.getParent(), "outside-");
        try {
            write("here.md", "# ours");
            write("other.md", "# theirs");
            Files.createSymbolicLink(root.resolve("link"), outside);
            Files.createSymbolicLink(root.resolve("link-file.md"), outside.resolve("other.md"));
        } catch (IOException | UnsupportedOperationException e) {
            // Symlink creation needs a privilege on stock Windows; the Bun side skips the same way.
            Assumptions.assumeTrue(false, "symlinks are not available here (" + e + ")");
            return;
        }
        try {
            // The fs-meta scan skips a symbolic link rather than following or recording it (FORMAT.md § 15 —
            // a v1 entry has no field for a link), and the daemon's scan does the same, so the two name
            // sources agree: neither a link to a directory (it can point at a parent and turn the walk into
            // a loop) nor a link to a file is in the listing.
            assertEquals(List.of("here.md"), relativeNames(SourceLister.files(root, "*.md")));
        } finally {
            deleteQuietly(outside);
        }
    }

    // ---------- the agreement statement ----------

    @Test
    void theTreeTheWalkersDisagreedAboutNowHasOneAnswer() throws IOException {
        // One tree, every shape the survey found the walkers disagreeing about, and the single answer the
        // migrated sites share. What each legacy walker used to do with this tree:
        //   EntityDiscovery (hipster-sql): every .java, no exclusions, so target/ and .jcodebuddy/ were
        //       "sources"; sorted, by the one rule it had.
        //   IocGeneration.javaFiles (hipster-ioc): skipped .jcodebuddy by a substring test on the whole
        //       absolute path, and walked target/ and .kilo/ as sources.
        //   EntityMetadataGenerator (hipster-entity): every .java, no exclusions, no order at all.
        //   EnumConstantOrderCli (hipster-entity): hand-kept skip list — .kilo/worktrees/, /target/,
        //       .jcodebuddy/ — and nothing about node_modules/ or a .gitignore rule.
        // The lister's answer to all of them: .kilo/, target/, .jcodebuddy/ and .git/ are never source,
        // node_modules/ and *.log are ignored by the tree's own .gitignore, and what remains is sorted.
        write(".gitignore", "node_modules/\n*.log\n");
        write("README.md", "# hi");
        write("src/Kept.java", "class Kept {}");
        write("target/Generated.java", "class Generated {}");
        write(".jcodebuddy/metadata/Cached.java", "class Cached {}");
        write(".git/hooks/Hook.java", "class Hook {}");
        write(".kilo/worktrees/copy/Deep.java", "class Deep {}");
        write("node_modules/pkg/index.js", "module.exports = 1;");
        write("notes.log", "noise");

        assertEquals(List.of("src/Kept.java"), relativeNames(SourceLister.javaFiles(root)));
        assertEquals(List.of(".gitignore", "README.md", "src/Kept.java"), relativeNames(SourceLister.files(root)));
        assertTrue(SourceLister.files(root).stream()
                        .noneMatch(file -> file.toString().contains("node_modules")
                                || file.toString().contains(".kilo")),
                "no walker may enter a nested checkout or a dependency tree again");
    }

    // ---------- the filtering-format directive (maintainer, 2026-12-12) ----------

    @Test
    void theFixedExclusionsComeFromTheLibrarysScanOptionsAndHoldWithoutAGitignore() throws IOException {
        // The tarball case and the directive's shape in one: a tree carrying no .gitignore at all, and the
        // fixed exclusions still hold — because they are the fs-meta library's scan options (its two default
        // names plus the three added through its ignoring builder), not a Java-side name list. .git and
        // .fs-meta are the two names the fs-meta scan never enters; target/, .jcodebuddy/ and .kilo/ are
        // this repository's build, tool and agent output.
        write(".git/hooks/Hook.java", "class Hook {}");
        write(".fs-meta/meta", "the trio");
        write("target/Generated.java", "class Generated {}");
        write(".jcodebuddy/metadata/Cached.java", "class Cached {}");
        write(".kilo/worktrees/copy/Deep.java", "class Deep {}");
        write("src/Kept.java", "class Kept {}");

        assertEquals(List.of("src/Kept.java"), relativeNames(SourceLister.files(root)));
        assertEquals(List.of("src/Kept.java"), relativeNames(SourceLister.javaFiles(root)));
    }

    @Test
    void theWalkFallbackWarnsOncePerEpisodeAndSaysWhatToStart() throws IOException {
        // The second half of the directive: the library's scan only when fsmeta cannot answer — and taking
        // it warns, once per fallback episode, with the reason and what to start. A temp root has no daemon
        // record, so this is the real fallback path end to end. (System.setErr is process-wide; this
        // module's tests run in one thread, which is what makes the capture honest.)
        write("src/A.java", "class A {}");
        PrintStream original = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try {
            System.setErr(new PrintStream(captured, true, StandardCharsets.UTF_8));
            assertEquals(List.of("src/A.java"), relativeNames(SourceLister.files(root)));
            String first = captured.toString(StandardCharsets.UTF_8);
            assertTrue(first.contains("[SourceLister]"), first);
            assertTrue(first.contains(root.toString()), first);
            assertTrue(first.contains("walking the tree"), first);
            assertTrue(first.contains("fsmeta daemon start"), "the warning must say what to start: " + first);
            captured.reset();
            assertEquals(List.of("src/A.java"), relativeNames(SourceLister.files(root)));
            assertEquals("", captured.toString(StandardCharsets.UTF_8),
                    "one warning per fallback episode, not one per call");
        } finally {
            System.setErr(original);
        }
    }

    @Test
    void anAttachThatCannotAnswerYieldsNoViewAndTheReason() throws IOException {
        // The open seam both the fallback and the daemon test use: an attach that cannot answer is not an
        // exception, it is a reason — the walk answers the call, and the caller (or the test) sees why the
        // daemon did not.
        SourceLister.Opened missing = SourceLister.open(root,
                new FsMetaDaemonDiscovery.Attach(null, "no fsmeta root list here"));
        assertNull(missing.tree());
        assertTrue(missing.problem().contains("no fsmeta root list"), missing.problem());

        SourceLister.Opened undiscovered = SourceLister.open(root, null);
        assertNull(undiscovered.tree());
        assertEquals("discovery did not run", undiscovered.problem());
    }

    private List<String> relativeNames(List<Path> files) {
        return files.stream().map(file -> root.relativize(file).toString().replace('\\', '/')).toList();
    }

    private Path write(String relative, String text) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
        return file;
    }

    private void deleteQuietly(Path path) {
        try (var walk = Files.walk(path)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(file -> {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException ignored) {
                    // Scratch outside the root; a leftover temp directory is not worth failing a test over.
                }
            });
        } catch (IOException ignored) {
            // Same: the temp directory may already be gone.
        }
    }
}