// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jcodebuddy.compile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * Per-file facts the <strong>compile</strong> can prove, written where other tools can read them.
 *
 * <p>The compile is the step that decides what is real: a class file exists because ECJ accepted the source, and
 * its constant pool names every type the compiler actually resolved. This class turns that into one entry per
 * Java file — relative path, content checksum, status, the classes it produced and the types it references — so a
 * planner, a generator or an editor can guard on it instead of re-parsing the tree, and can tell "my metadata is
 * stale" from "my metadata is current" by comparing one hash.</p>
 *
 * <p><strong>Per file, on purpose.</strong> A project with one broken file still compiles the others, and a tool
 * that needs facts about one file must not be blocked by an unrelated error: every entry stands alone, and a file
 * whose compile failed is written with {@code status: "failed"} rather than being omitted.</p>
 *
 * <p>The checksum is **the engine's content hash** ({@code ContentHash}, WyHash64 over LF-normalised bytes),
 * supplied by the caller: this module is deliberately dependency-light (ECJ and JUnit) and must not own a second
 * hash function, so the tool that has the engine computes the checksum and passes it in. One primitive, one
 * meaning — the same value the class index and the incremental build use.</p>
 *
 * <p>The writer prints its own JSON rather than pulling in a JSON library, for the same dependency reason.</p>
 */
public final class CompiledLedger {

    /** One Java file's proven facts. {@code path} is relative to the module root. */
    public record Entry(String path, String checksum, String status, List<String> classes,
                        List<String> references, int errors, long bytes) {

        public Entry {
            path = path == null ? "" : path;
            checksum = checksum == null ? "" : checksum;
            status = status == null ? "compiled" : status;
            classes = classes == null ? List.of() : List.copyOf(classes);
            references = references == null ? List.of() : List.copyOf(references);
            bytes = Math.max(0L, bytes);
        }
    }

    /** What one class file says: its own name and the types it names. */
    public record ClassFacts(String fqn, List<String> references) {
    }

    private CompiledLedger() {
    }

    /**
     * The types a class file names: its own name, its supertypes, and every type in a class or descriptor
     * reference.
     *
     * <p>Read from the constant pool, which is what the compiler resolved — a type named only in a body (a
     * {@code X.class} literal, a cast, a {@code new}) is in there, which is exactly the reference class the source
     * graph kept missing. Descriptor strings are scanned for {@code L…;} as well, because a field's or method's
     * type may appear only inside a descriptor, never as its own class entry.</p>
     */
    public static ClassFacts facts(Path classFile) throws IOException {
        return facts(Files.readAllBytes(classFile));
    }

    public static ClassFacts facts(byte[] classBytes) {
        if (classBytes == null || classBytes.length < 10) {
            return new ClassFacts("", List.of());
        }
        try {
            return readConstantPool(classBytes);
        } catch (RuntimeException malformed) {
            // A class file this tool cannot read contributes no facts; the caller records the entry as failed
            // rather than inventing a name.
            return new ClassFacts("", List.of());
        }
    }

    private static ClassFacts readConstantPool(byte[] bytes) {
        Cursor cursor = new Cursor(bytes);
        if (cursor.u4() != 0xCAFEBABEL) {
            return new ClassFacts("", List.of());
        }
        cursor.u2(); // minor
        cursor.u2(); // major
        int count = cursor.u2();
        String[] utf8 = new String[count];
        int[] classNames = new int[count];
        Set<String> found = new LinkedHashSet<>();
        for (int index = 1; index < count; index++) {
            int tag = cursor.u1();
            switch (tag) {
                case 1 -> {
                    int length = cursor.u2();
                    utf8[index] = new String(bytes, cursor.position(), length, StandardCharsets.UTF_8);
                    cursor.skip(length);
                }
                case 3, 4 -> cursor.skip(4);
                case 5, 6 -> {
                    cursor.skip(8);
                    index++; // 8-byte constants take two slots
                }
                case 7 -> classNames[index] = cursor.u2();
                case 8, 16, 19, 20 -> cursor.skip(2);
                case 9, 10, 11, 12, 17, 18 -> cursor.skip(4);
                case 15 -> cursor.skip(3);
                default -> {
                    return new ClassFacts("", List.of());
                }
            }
        }
        // Every Class entry names a type; every UTF8 that looks like a descriptor or signature carries more.
        for (int index = 1; index < count; index++) {
            if (classNames[index] != 0) {
                String name = utf8[classNames[index]];
                addDotted(found, name);
            } else if (utf8[index] != null && looksLikeDescriptor(utf8[index])) {
                collectDescriptorTypes(found, utf8[index]);
            }
        }
        String own = ownName(bytes, cursor, utf8, classNames);
        if (!own.isEmpty()) {
            found.add(own);
        }
        found.remove("");
        List<String> references = new ArrayList<>(found);
        references.sort(Comparator.naturalOrder());
        references.remove(own);
        return new ClassFacts(own, List.copyOf(references));
    }

    private static String ownName(byte[] bytes, Cursor cursor, String[] utf8, int[] classNames) {
        try {
            int access = cursor.u2();
            if (access < 0) {
                return "";
            }
            int thisClass = cursor.u2();
            if (thisClass <= 0 || thisClass >= classNames.length || classNames[thisClass] == 0) {
                return "";
            }
            String internal = utf8[classNames[thisClass]];
            return internal == null ? "" : internal.replace('/', '.');
        } catch (RuntimeException truncated) {
            return "";
        }
    }

    private static boolean looksLikeDescriptor(String text) {
        return text.startsWith("(") || text.startsWith("L") || text.startsWith("[") || text.contains("L");
    }

    /** Collects {@code L…;} names from a descriptor or a generic signature. */
    private static void collectDescriptorTypes(Set<String> sink, String text) {
        int at = 0;
        while (at < text.length()) {
            char current = text.charAt(at);
            if (current != 'L') {
                at++;
                continue;
            }
            int end = text.indexOf(';', at + 1);
            if (end < 0) {
                return;
            }
            String candidate = text.substring(at + 1, end);
            int generic = candidate.indexOf('<');
            if (generic >= 0) {
                candidate = candidate.substring(0, generic);
            }
            addDotted(sink, candidate);
            at = end + 1;
        }
    }

    private static void addDotted(Set<String> sink, String internalName) {
        if (internalName == null) {
            return;
        }
        String name = internalName.trim();
        if (name.isEmpty() || name.startsWith("[")) {
            return;
        }
        sink.add(name.replace('/', '.'));
    }

    /** One entry per file, with the hash and the class facts that file produced. */
    public static List<Entry> entries(Path moduleRoot, Map<String, List<ClassFacts>> factsBySource,
                                      Map<String, Integer> errorsBySource,
                                      Map<String, String> checksums) throws IOException {
        List<Entry> entries = new ArrayList<>();
        for (Map.Entry<String, List<ClassFacts>> source : new TreeMap<>(factsBySource).entrySet()) {
            Path file = moduleRoot.resolve(source.getKey());
            Set<String> classes = new TreeSet<>();
            Set<String> references = new TreeSet<>();
            for (ClassFacts facts : source.getValue()) {
                if (!facts.fqn().isEmpty()) {
                    classes.add(facts.fqn());
                }
                references.addAll(facts.references());
            }
            references.removeAll(classes);
            String status = errorsBySource.getOrDefault(source.getKey(), 0) > 0 ? "failed" : "compiled";
            long size = Files.isRegularFile(file) ? Files.size(file) : 0L;
            entries.add(new Entry(source.getKey(), checksums.getOrDefault(source.getKey(), ""), status,
                    List.copyOf(classes), List.copyOf(references),
                    errorsBySource.getOrDefault(source.getKey(), 0), size));
        }
        return entries;
    }

    /**
     * Writes the ledger as one JSON document.
     *
     * <p>Written whole rather than appended: a consumer must never read half a ledger, and a run that dies leaves
     * the previous file rather than a truncated one. Entries are sorted by path for a stable diff.</p>
     */
    public static void write(Path file, String module, List<Entry> entries, Map<String, String> moduleInfo)
            throws IOException {
        StringBuilder json = new StringBuilder();
        json.append("{\n  \"format\": 1,\n  \"module\": ").append(quote(module)).append(",\n");
        if (moduleInfo != null && !moduleInfo.isEmpty()) {
            json.append("  \"host\": {");
            int at = 0;
            for (Map.Entry<String, String> info : moduleInfo.entrySet()) {
                json.append(at++ == 0 ? "" : ", ").append(quote(info.getKey())).append(": ")
                        .append(quote(info.getValue()));
            }
            json.append("},\n");
        }
        json.append("  \"files\": [");
        List<Entry> sorted = new ArrayList<>(entries);
        sorted.sort(Comparator.comparing(Entry::path));
        for (int index = 0; index < sorted.size(); index++) {
            Entry entry = sorted.get(index);
            json.append(index == 0 ? "\n" : ",\n");
            json.append("    {\"path\": ").append(quote(entry.path()))
                    .append(", \"checksum\": ").append(quote(entry.checksum()))
                    .append(", \"status\": ").append(quote(entry.status()))
                    .append(", \"errors\": ").append(entry.errors())
                    .append(", \"bytes\": ").append(entry.bytes())
                    .append(", \"classes\": ").append(quoteArray(entry.classes()))
                    .append(", \"references\": ").append(quoteArray(entry.references()))
                    .append(" }");
        }
        json.append(sorted.isEmpty() ? "]\n}\n" : "\n  ]\n}\n");
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(file, json.toString(), StandardCharsets.UTF_8);
    }

    private static String quoteArray(List<String> values) {
        StringBuilder text = new StringBuilder("[");
        for (int index = 0; index < values.size(); index++) {
            text.append(index == 0 ? "" : ",").append(quote(values.get(index)));
        }
        return text.append(']').toString();
    }

    private static String quote(String value) {
        StringBuilder text = new StringBuilder("\"");
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            switch (current) {
                case '"' -> text.append("\\\"");
                case '\\' -> text.append("\\\\");
                case '\n' -> text.append("\\n");
                case '\r' -> text.append("\\r");
                case '\t' -> text.append("\\t");
                default -> {
                    if (current < 0x20) {
                        text.append(String.format("\\u%04x", (int) current));
                    } else {
                        text.append(current);
                    }
                }
            }
        }
        return text.append('"').toString();
    }

    /** Every {@code .class} file under a directory, sorted. */
    public static List<Path> classFiles(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.walk(directory)) {
            return walk.filter(path -> Files.isRegularFile(path) && path.toString().endsWith(".class"))
                    .sorted().toList();
        }
    }

    /** A bounds-checked reader over the class bytes; a truncated file throws and the caller records "unknown". */
    private static final class Cursor {
        private final byte[] bytes;
        private int at;

        private Cursor(byte[] bytes) {
            this.bytes = bytes;
        }

        private int position() {
            return at;
        }

        private void skip(int count) {
            if (count < 0 || at + count > bytes.length) {
                throw new IndexOutOfBoundsException(at + "+" + count + " > " + bytes.length);
            }
            at += count;
        }

        private int u1() {
            if (at + 1 > bytes.length) {
                throw new IndexOutOfBoundsException(at + 1 + " > " + bytes.length);
            }
            return bytes[at++] & 0xFF;
        }

        private int u2() {
            if (at + 2 > bytes.length) {
                throw new IndexOutOfBoundsException(at + 2 + " > " + bytes.length);
            }
            int value = ((bytes[at] & 0xFF) << 8) | (bytes[at + 1] & 0xFF);
            at += 2;
            return value;
        }

        private long u4() {
            if (at + 4 > bytes.length) {
                throw new IndexOutOfBoundsException(at + 4 + " > " + bytes.length);
            }
            long value = ((long) (bytes[at] & 0xFF) << 24) | ((bytes[at + 1] & 0xFF) << 16)
                    | ((bytes[at + 2] & 0xFF) << 8) | (bytes[at + 3] & 0xFF);
            at += 4;
            return value;
        }
    }
}
