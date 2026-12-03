// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jcodebuddy.compile.plan;

import hr.hrg.jcodebuddy.engine.source.SourceReader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Parses source files with the engine's reader and says whether each is readable — the probe for a file the
 * index refuses.
 *
 * <p>An index pass parses a whole module, so when one file defeats the parser (an OpenRewrite javac-visitor
 * {@code NullPointerException}, say) the loop "edit the file, re-index the module" costs minutes per attempt.
 * This answers the same question for one file in about a second, which is what makes bisecting a single
 * suspect construct practical.</p>
 *
 * <p>It reports exactly what the index would: {@link SourceReader#readText} is the same call, and its
 * {@code readable()} verdict is the one that decides a row. It prints no source text — the file's name is its
 * own business, and the caller already knows which file it asked about.</p>
 *
 * <p>With {@code --bisect} it goes further: it blanks out the type body's members in halves, parses each
 * variant, and reports the <strong>line range</strong> of the smallest member that still fails. That turns
 * "find the construct" into "look at these lines". The variants are parsed in-process, so a bisect of thirty
 * members costs seconds; line numbers are preserved because a removed member is replaced by its own newlines.</p>
 *
 * <pre>
 * ParseProbeMain --file &lt;path.java&gt; [--file &lt;path.java&gt;]... [--bisect]
 * </pre>
 *
 * <p>Exit code 0 when every file is readable, 3 when one is not (the same code the index uses for an
 * unreadable file), 2 for a bad command line.</p>
 */
public final class ParseProbeMain {

    private static final String USAGE =
            "usage: ParseProbeMain --file <path.java> [--file <path.java>]... [--bisect]";

    private ParseProbeMain() {
    }

    public static void main(String[] args) {
        List<Path> files = new ArrayList<>();
        boolean bisect = false;
        for (int index = 0; index < args.length; index++) {
            switch (args[index]) {
                case "--file" -> {
                    if (index + 1 >= args.length || args[index + 1].startsWith("--")) {
                        System.err.println("--file needs a value");
                        System.err.println(USAGE);
                        System.exit(2);
                        return;
                    }
                    files.add(Path.of(args[++index]));
                }
                case "--bisect" -> bisect = true;
                case "--help", "-h" -> {
                    System.out.println(USAGE);
                    return;
                }
                default -> {
                    System.err.println("unknown argument: " + args[index]);
                    System.err.println(USAGE);
                    System.exit(2);
                    return;
                }
            }
        }
        if (files.isEmpty()) {
            System.err.println(USAGE);
            System.exit(2);
            return;
        }
        int failures = 0;
        for (Path file : files) {
            String source;
            try {
                source = Files.readString(file, StandardCharsets.UTF_8);
            } catch (IOException unreadable) {
                failures++;
                System.out.println("UNREADABLE " + file + ": " + firstLine(unreadable.getMessage()));
                continue;
            }
            if (readable(source)) {
                System.out.println("OK         " + file + " (" + source.length() + " chars)");
                continue;
            }
            failures++;
            System.out.println("FAILED     " + file + ": " + reason(source));
            if (bisect) {
                bisect(file, source);
            }
        }
        System.exit(failures == 0 ? 0 : 3);
    }

    // ── the bisect ─────────────────────────────────────────────────────────────────────────────

    /**
     * Blanks the type body's members in halves until the smallest failing one is found, and prints its lines.
     *
     * <p>A parse failure is monotone in the members kept — removing code cannot make the remaining code
     * unparseable — so a binary search is sound. The one case where it is not is a failure that needs a
     * <em>combination</em> of two members (an attribution that depends on both); the search detects that (neither
     * half fails alone) and reports the pair of ranges instead of guessing one.</p>
     */
    private static void bisect(Path file, String source) {
        int bodyStart = firstTypeBody(source);
        if (bodyStart < 0) {
            System.out.println("bisect     " + file + ": no type body found to bisect");
            return;
        }
        int bodyEnd = matchingBrace(source, bodyStart);
        if (bodyEnd < 0) {
            System.out.println("bisect     " + file + ": the type body is not closed, so it cannot be split");
            return;
        }
        List<int[]> members = members(source, bodyStart, bodyEnd);
        if (members.isEmpty()) {
            System.out.println("bisect     " + file + ": the type has no members to split");
            return;
        }
        if (readable(variant(source, members, List.of()))) {
            // The shell alone parses: the failure is in the members.
        } else {
            System.out.println("bisect     " + file + ": the failure is outside the members "
                    + "(imports, annotations or the type header), lines 1-" + lineOf(source, bodyStart));
            return;
        }
        List<Integer> candidate = IntStream.range(0, members.size()).boxed().collect(Collectors.toList());
        while (candidate.size() > 1) {
            int half = candidate.size() / 2;
            List<Integer> left = candidate.subList(0, half);
            List<Integer> right = candidate.subList(half, candidate.size());
            if (!readable(variant(source, members, left))) {
                candidate = new ArrayList<>(left);
            } else if (!readable(variant(source, members, right))) {
                candidate = new ArrayList<>(right);
            } else {
                System.out.println("bisect     " + file + ": the failure needs more than one member — lines "
                        + span(source, members, left) + " together with lines " + span(source, members, right));
                return;
            }
        }
        int[] member = members.get(candidate.get(0));
        System.out.println("bisect     " + file + ": the failing construct is in lines "
                + lineOf(source, member[0]) + "-" + lineOf(source, member[1])
                + " (member " + (candidate.get(0) + 1) + " of " + members.size() + ")");
    }

    private static String span(String source, List<int[]> members, List<Integer> indices) {
        int start = Integer.MAX_VALUE;
        int end = -1;
        for (int index : indices) {
            start = Math.min(start, members.get(index)[0]);
            end = Math.max(end, members.get(index)[1]);
        }
        return lineOf(source, start) + "-" + lineOf(source, end);
    }

    /** The source with only the given members kept; a removed member is replaced by its own newlines. */
    private static String variant(String source, List<int[]> members, List<Integer> keep) {
        Set<Integer> kept = Set.copyOf(keep);
        StringBuilder text = new StringBuilder(source.length());
        int at = 0;
        for (int index = 0; index < members.size(); index++) {
            int[] member = members.get(index);
            text.append(source, at, member[0]);
            if (kept.contains(index)) {
                text.append(source, member[0], member[1]);
            } else {
                for (int offset = member[0]; offset < member[1]; offset++) {
                    if (source.charAt(offset) == '\n') {
                        text.append('\n');
                    }
                }
            }
            at = member[1];
        }
        text.append(source, at, source.length());
        return text.toString();
    }

    // ── the text helpers ───────────────────────────────────────────────────────────────────────

    private static boolean readable(String source) {
        try {
            SourceReader.Read read = SourceReader.readText(source);
            return read.readable() && read.unit() != null;
        } catch (RuntimeException failed) {
            return false;
        }
    }

    private static String reason(String source) {
        try {
            List<String> problems = SourceReader.problemsIn(source);
            return problems.isEmpty() ? "javac rejected the text" : firstLine(problems.get(0));
        } catch (RuntimeException failed) {
            return failed.getClass().getSimpleName();
        }
    }

    /** The index of the first top-level {@code {} — the type body's opening brace. */
    private static int firstTypeBody(String source) {
        for (int at = 0; at < source.length(); at++) {
            char c = source.charAt(at);
            if (c == '{') {
                return at;
            }
        }
        return -1;
    }

    /** The index of the brace that closes the one at {@code open}, or -1. Comments and strings are ignored. */
    private static int matchingBrace(String source, int open) {
        int depth = 0;
        for (int at = open; at < source.length(); at++) {
            char c = source.charAt(at);
            if (c == '"' || c == '\'') {
                at = skipQuoted(source, at);
                if (at < 0) {
                    return -1;
                }
                continue;
            }
            if (c == '/' && at + 1 < source.length()) {
                char next = source.charAt(at + 1);
                if (next == '/') {
                    int newline = source.indexOf('\n', at);
                    at = newline < 0 ? source.length() : newline;
                    continue;
                }
                if (next == '*') {
                    int close = source.indexOf("*/", at + 2);
                    if (close < 0) {
                        return -1;
                    }
                    at = close + 1;
                    continue;
                }
            }
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return at;
                }
            }
        }
        return -1;
    }

    private static int skipQuoted(String source, int at) {
        char quote = source.charAt(at);
        for (int index = at + 1; index < source.length(); index++) {
            char c = source.charAt(index);
            if (c == '\\') {
                index++;
            } else if (c == quote) {
                return index;
            } else if (c == '\n') {
                return -1;
            }
        }
        return -1;
    }

    /**
     * The type body's members as byte ranges: a member ends at the top-level {@code ;} of a field or the
     * {@code }}} of a method, constructor or initializer, and nested braces are skipped.
     */
    private static List<int[]> members(String source, int bodyStart, int bodyEnd) {
        List<int[]> members = new ArrayList<>();
        int start = bodyStart + 1;
        int depth = 0;
        for (int at = bodyStart + 1; at < bodyEnd; at++) {
            char c = source.charAt(at);
            if (c == '"' || c == '\'') {
                int next = skipQuoted(source, at);
                if (next < 0) {
                    return members;
                }
                at = next;
                continue;
            }
            if (c == '/' && at + 1 < source.length()) {
                char next = source.charAt(at + 1);
                if (next == '/') {
                    int newline = source.indexOf('\n', at);
                    at = newline < 0 ? bodyEnd : newline;
                    continue;
                }
                if (next == '*') {
                    int close = source.indexOf("*/", at + 2);
                    if (close < 0) {
                        return members;
                    }
                    at = close + 1;
                    continue;
                }
            }
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    addMember(source, members, start, at + 1);
                    start = at + 1;
                }
            } else if (c == ';' && depth == 0) {
                addMember(source, members, start, at + 1);
                start = at + 1;
            }
        }
        addMember(source, members, start, bodyEnd);
        return members;
    }

    private static void addMember(String source, List<int[]> members, int start, int end) {
        if (end <= start) {
            return;
        }
        // Leading whitespace/newlines belong to the separator between members, not to the member: the reported
        // line range must start on the member's own first line.
        while (start < end && Character.isWhitespace(source.charAt(start))) {
            start++;
        }
        while (end > start && Character.isWhitespace(source.charAt(end - 1))) {
            end--;
        }
        if (end > start && !source.substring(start, end).isBlank()) {
            members.add(new int[]{start, end});
        }
    }

    private static int lineOf(String source, int index) {
        int line = 1;
        for (int at = 0; at < index && at < source.length(); at++) {
            if (source.charAt(at) == '\n') {
                line++;
            }
        }
        return line;
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "";
        }
        int newline = message.indexOf('\n');
        return newline < 0 ? message : message.substring(0, newline);
    }
}
