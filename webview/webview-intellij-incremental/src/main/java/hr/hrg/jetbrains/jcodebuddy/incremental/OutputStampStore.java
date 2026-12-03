// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jetbrains.jcodebuddy.incremental;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

/**
 * Remembers what each module output directory looked like after this plugin last compiled it.
 *
 * <p>The incremental rebuild keys on <em>source</em> hashes, which cannot see a build tool rewriting the
 * <strong>class files</strong>: after Maven compiles the same sources, nothing changed from the plugin's point
 * of view, so a rebuild skipped them and left Maven's bytecode in place. The stamp is the output's file count
 * plus the newest modification time — enough to notice that someone else wrote there, so the rebuild can fall
 * back to a full pass instead of reporting "no changes".</p>
 *
 * <p>The file is project output, not source: {@code .jcodebuddy/cache/incremental-build/output-stamps.properties}.
 * A missing or unreadable store is not an error; it just means the first rebuild cannot tell and compiles.</p>
 */
final class OutputStampStore {

    private static final String FILE = "output-stamps.properties";

    private final Path file;

    OutputStampStore(Path projectRoot) {
        this.file = projectRoot.resolve(".jcodebuddy").resolve("cache")
                .resolve("incremental-build").resolve(FILE);
    }

    Path file() {
        return file;
    }

    /** The stamps last saved, keyed by the module output's absolute path. */
    Map<String, String> load() {
        Map<String, String> stamps = new LinkedHashMap<>();
        if (!Files.isRegularFile(file)) {
            return stamps;
        }
        Properties properties = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            properties.load(in);
        } catch (IOException unreadable) {
            return stamps;
        }
        for (String name : properties.stringPropertyNames()) {
            stamps.put(name, properties.getProperty(name));
        }
        return stamps;
    }

    void save(Map<String, String> stamps) {
        Properties properties = new Properties();
        properties.putAll(stamps);
        try {
            Files.createDirectories(file.getParent());
            Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
            try (OutputStream out = Files.newOutputStream(temporary)) {
                properties.store(out, "module output stamps after the last JCodeBuddy compile");
            }
            Files.move(temporary, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
            // A lost stamp costs one extra full compile, never correctness.
        }
    }
}
