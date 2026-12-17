package hr.hrg.daggerport.tooling;

import hr.hrg.daggerport.tooling.DaggerPortGenerator.OutputFile;
import hr.hrg.daggerport.tooling.DaggerPortGenerator.RenderResult;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The step-6 oracle diff: the real nexios tree rendered by {@link NexiosRealTree}, against the
 * committed Dagger 2.55 output — file set first, then file for file.
 *
 * <p>The comparison is token-level, not textual. Dagger's printer wraps lines at its own column
 * budget, and the port's parity target is structural (plan key decision 2), so a byte diff would
 * fail on wrapping everywhere; instead both sides are lexed — strings and chars kept whole,
 * comments and whitespace dropped — and the token streams compared. A token difference is a real
 * structural difference: a missing or extra member, a different signature, a different field name,
 * a different wiring call, a different aggregation order.</p>
 *
 * <p>The gate run renders the tree (minutes) and dumps the result under {@code target/oracle-diff}
 * so {@code -Ddaggerport.offlineDiff=true} re-diffs the same render — and re-reads the failure
 * report — without paying for the render again. Every failure lands in
 * {@code target/oracle-diff/failures.txt}; the test prints the first twenty.</p>
 */
class NexiosOracleDiffTest {

    private static final Path FAILURES = Path.of("target/oracle-diff/failures.txt");

    /**
     * Oracle files whose import block was hand-edited after generation, excused from the
     * lexicographic import order the other 592 files all follow: nexios commit #1696 added the
     * {@code EntityEventHub} parameter to {@code ChatBotConfigDao} and the committed factory's
     * import block gained it in insertion position (before the dagger group) — a position
     * JavaPoet's {@code TreeSet}-sorted emission cannot produce. The file is still compared,
     * with both import blocks sorted first, so its content parity is checked while the
     * artifact itself is excused.
     */
    private static final Set<String> HAND_EDITED_IMPORT_ORDER = Set.of(
            "com/hrg/ucc/dao2/ChatBotConfigDao_Factory.java");

    @Test
    void oracleParity() throws Exception {
        assumeTrue(!Boolean.getBoolean("daggerport.offlineDiff"),
                "offline mode: the gate render is skipped");
        assumeTrue(NexiosRealTree.present(), "nexios oracle tree not present: " + NexiosRealTree.ORACLE);
        long started = System.currentTimeMillis();
        RenderResult result = NexiosRealTree.render();
        System.out.println("[oracle-diff] render in " + (System.currentTimeMillis() - started)
                + "ms; refused=" + result.refused() + " files=" + result.files().size());
        assertFalse(result.refused(), () -> "the real tree must render cleanly: " + result.divergences());
        for (OutputFile file : result.files()) {
            Files.createDirectories(file.path().getParent());
            Files.writeString(file.path(), file.text(), StandardCharsets.UTF_8);
        }
        diff(NexiosRealTree.oracleFiles(), NexiosRealTree.renderedFiles(result));
    }

    @Test
    void offlineDiffOfDumpedRender() throws Exception {
        assumeTrue(Boolean.getBoolean("daggerport.offlineDiff"),
                "set -Ddaggerport.offlineDiff=true to re-diff the dumped render without rendering");
        assumeTrue(Files.isDirectory(NexiosRealTree.JAVA_OUT),
                "no dumped render under " + NexiosRealTree.JAVA_OUT + " — run the gate test first");
        Map<String, String> generated = new TreeMap<>();
        try (var walk = Files.walk(NexiosRealTree.JAVA_OUT)) {
            for (Path path : walk.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java")).toList()) {
                generated.put(NexiosRealTree.relative(NexiosRealTree.JAVA_OUT, path),
                        Files.readString(path, StandardCharsets.UTF_8));
            }
        }
        diff(NexiosRealTree.oracleFiles(), generated);
    }

    private void diff(Map<String, String> oracle, Map<String, String> generated) throws Exception {
        Set<String> missing = new TreeSet<>(oracle.keySet());
        missing.removeAll(generated.keySet());
        Set<String> extra = new TreeSet<>(generated.keySet());
        extra.removeAll(oracle.keySet());
        assertTrue(missing.isEmpty() && extra.isEmpty(),
                () -> "the file sets must match: missing " + missing.size() + " "
                        + missing.stream().limit(10).toList() + ", extra " + extra.size() + " "
                        + extra.stream().limit(10).toList());

        List<String> failures = new ArrayList<>();
        int identical = 0;
        for (Map.Entry<String, String> file : oracle.entrySet()) {
            String oracleText = file.getValue();
            String generatedText = generated.get(file.getKey());
            if (HAND_EDITED_IMPORT_ORDER.contains(file.getKey())) {
                oracleText = sortImportLines(oracleText);
                generatedText = sortImportLines(generatedText);
            }
            String divergence = firstTokenDivergence(oracleText, generatedText);
            if (divergence == null) {
                identical++;
            } else {
                failures.add(file.getKey() + ": " + divergence);
            }
        }
        Files.createDirectories(FAILURES.getParent());
        Files.writeString(FAILURES, String.join(System.lineSeparator(), failures),
                StandardCharsets.UTF_8);
        System.out.println("[oracle-diff] " + identical + "/" + oracle.size()
                + " files token-identical, " + failures.size() + " differ; report: " + FAILURES);
        for (String failure : failures.stream().limit(20).toList()) {
            System.out.println("  " + failure);
        }
        assertTrue(failures.isEmpty(), failures.size() + " of " + oracle.size()
                + " files differ from the oracle — first 20 printed above, full report " + FAILURES);
    }

    /**
     * The first structural difference between two files, or {@code null} when their token streams
     * are equal. The report window centres the divergent token so one read of the report locates
     * the emitter bug that produced it.
     */
    private static String firstTokenDivergence(String oracleText, String generatedText) {
        List<String> oracle = tokenize(oracleText);
        List<String> generated = tokenize(generatedText);
        int limit = Math.min(oracle.size(), generated.size());
        for (int i = 0; i < limit; i++) {
            if (!oracle.get(i).equals(generated.get(i))) {
                return "token " + i + " differs: oracle <" + window(oracle, i) + ">"
                        + " generated <" + window(generated, i) + ">";
            }
        }
        if (oracle.size() != generated.size()) {
            return "token count differs: oracle " + oracle.size() + " vs generated " + generated.size()
                    + " (tail oracle <" + window(oracle, limit) + ">"
                    + " generated <" + window(generated, limit) + ">)";
        }
        return null;
    }

    private static String window(List<String> tokens, int at) {
        int from = Math.max(0, at - 4);
        int to = Math.min(tokens.size(), at + 8);
        return String.join(" ", tokens.subList(from, to));
    }

    /** The file's import lines sorted in place — the artifact files' one excused difference. */
    private static String sortImportLines(String source) {
        List<String> lines = new ArrayList<>(Arrays.asList(source.split("\\R", -1)));
        List<String> imports = new ArrayList<>();
        List<Integer> slots = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).startsWith("import ")) {
                imports.add(lines.get(i).trim());
                slots.add(i);
                lines.set(i, "");
            }
        }
        imports.sort(null);
        for (int k = 0; k < slots.size(); k++) {
            lines.set(slots.get(k), imports.get(k));
        }
        return String.join("\n", lines);
    }

    /**
     * A minimal Java lexer for the comparison: string and char literals become single tokens
     * (escapes honoured), {@code //} and block comments are dropped, identifiers and numbers run
     * to their natural end, and every other character is its own token. Whitespace never reaches
     * the output, so formatting is invisible by construction.
     */
    private static List<String> tokenize(String source) {
        List<String> tokens = new ArrayList<>();
        int i = 0;
        int length = source.length();
        while (i < length) {
            char c = source.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (c == '/' && i + 1 < length && source.charAt(i + 1) == '/') {
                i += 2;
                while (i < length && source.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && i + 1 < length && source.charAt(i + 1) == '*') {
                i += 2;
                while (i < length && !(source.charAt(i) == '*' && i + 1 < length
                        && source.charAt(i + 1) == '/')) {
                    i++;
                }
                i += 2;
            } else if (c == '"' || c == '\'') {
                int start = i++;
                while (i < length) {
                    char s = source.charAt(i);
                    i++;
                    if (s == '\\') {
                        i++;
                    } else if (s == c) {
                        break;
                    }
                }
                tokens.add(source.substring(start, i));
            } else if (Character.isLetter(c) || c == '_' || c == '$') {
                int start = i;
                while (i < length && isJavaPart(source.charAt(i))) {
                    i++;
                }
                tokens.add(source.substring(start, i));
            } else if (Character.isDigit(c)) {
                int start = i;
                while (i < length && (isJavaPart(source.charAt(i)) || source.charAt(i) == '.')) {
                    i++;
                }
                tokens.add(source.substring(start, i));
            } else {
                tokens.add(String.valueOf(c));
                i++;
            }
        }
        return tokens;
    }

    private static boolean isJavaPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }
}