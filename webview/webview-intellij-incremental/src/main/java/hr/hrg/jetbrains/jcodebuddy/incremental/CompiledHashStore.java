package hr.hrg.jetbrains.jcodebuddy.incremental;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.io.ByteArrayOutputStream;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Content hashes of the source files that were successfully compiled in the previous generation.
 *
 * <p>This is the authoritative startup check. The fs-meta batch marker only says where the daemon
 * subscription should resume; if a batch was missed, failed, or the plugin was stopped, the hash map still
 * identifies exactly which source files differ from the last successful compile.</p>
 */
public final class CompiledHashStore {

    private static final String FILE = "compiled-hashes.tsv";

    private final Path file;

    public CompiledHashStore(Path projectRoot) {
        this.file = projectRoot.resolve(".jcodebuddy").resolve("cache")
                .resolve("incremental-build").resolve(FILE);
    }

    public Path file() {
        return file;
    }

    public State load() {
        if (!Files.isRegularFile(file)) {
            return new State("", Map.of());
        }
        String signature = "";
        Map<Path, String> hashes = new LinkedHashMap<>();
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line.startsWith("# signature ")) {
                    signature = decode(line.substring("# signature ".length()));
                    continue;
                }
                if (line.isBlank() || line.startsWith("#")) {
                    continue;
                }
                String[] fields = line.split("\t", 2);
                if (fields.length != 2) {
                    continue;
                }
                try {
                    hashes.put(Path.of(decode(fields[0])), fields[1]);
                } catch (RuntimeException malformed) {
                    // Ignore one corrupt entry; the missing hash will cause a recompile.
                }
            }
        } catch (IOException unreadable) {
            return new State("", Map.of());
        }
        return new State(signature, Map.copyOf(hashes));
    }

    public void save(String signature, Map<Path, String> hashes) throws IOException {
        Files.createDirectories(file.getParent());
        StringBuilder content = new StringBuilder("# signature ").append(encode(signature)).append('\n');
        for (Map.Entry<Path, String> entry : hashes.entrySet()) {
            content.append(encode(entry.getKey().toString())).append('\t')
                    .append(entry.getValue()).append('\n');
        }
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temporary, content.toString(), StandardCharsets.UTF_8);
        try {
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public void clear() {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // Best effort.
        }
    }

    /**
     * The content hash of a file: <strong>WyHash64</strong> over its bytes, CRLF normalised to LF, as
     * 16 lowercase hex characters — the same content identity the engine's {@code ContentHash} produces
     * (AGENTS.md § 2: WyHash is the only content hash in this repository; SHA-256 is not an option).
     */
    public static String hash(Path source) throws IOException {
        return hash(Files.readAllBytes(source));
    }

    /** {@link #hash(Path)} for content already in memory; normalises line endings first. */
    public static String hash(byte[] content) {
        return String.format("%016x", hr.hrg.wyhash.Wyhash64.hash(0, normalizeLineEndings(content)));
    }

    /**
     * {@code \r\n} and lone {@code \r} become {@code \n}; every other byte is untouched. A CRLF checkout
     * and an LF checkout of the same code must hash the same, or the hash store becomes a property of the
     * developer's git configuration.
     */
    private static byte[] normalizeLineEndings(byte[] content) {
        java.io.ByteArrayOutputStream normalized = new java.io.ByteArrayOutputStream(content.length);
        for (int index = 0; index < content.length; index++) {
            byte current = content[index];
            if (current == '\r') {
                normalized.write('\n');
                if (index + 1 < content.length && content[index + 1] == '\n') {
                    index++;
                }
            } else {
                normalized.write(current);
            }
        }
        return normalized.toByteArray();
    }

    private static String hex(byte[] bytes) {
        StringBuilder value = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            value.append(Character.forDigit((b >>> 4) & 0xf, 16));
            value.append(Character.forDigit(b & 0xf, 16));
        }
        return value.toString();
    }

    private static String encode(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String decode(String value) {
        return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
    }

    public record State(String signature, Map<Path, String> hashes) {
    }
}
