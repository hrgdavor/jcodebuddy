// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jetbrains.jcodebuddy.incremental;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Learns the smallest classpath each module needs, and remembers it.
 *
 * <p>The measured problem: the union of every module's dependencies is 220 entries, and ECJ's resolve phase
 * cost 3,949 ms with it against 1,960 ms with the module's own 150-entry classpath — the same sources, the same
 * machine ({@code --classpath-file} replay, 2026-11-28). The union exists because the IDE's module model
 * under-reports dependencies (a module compiled with its own {@code orderEntries} lost {@code dagger}), so it
 * cannot simply be dropped.</p>
 *
 * <p>What this does instead: a module starts with its own dependencies plus the outputs of every module, and when
 * a compile fails with "cannot be resolved" diagnostics, the <strong>packages named in those diagnostics</strong>
 * are looked up in the union's remaining jars. Only jars providing a missing package are added, and the result is
 * persisted per module. The next build starts from that learned set, so the 70 irrelevant entries stop being paid
 * for — while correctness is preserved because every added jar was required by a real diagnostic.</p>
 */
final class ClasspathLearner {

    private static final String FILE = "learned-classpath.properties";

    /**
     * The stored shape of a calibration. 0.1.19 wrote only the extra jars it had learned; from 0.1.22 the value
     * is the module's whole classpath. An entry without this marker is the old shape and must not be used as a
     * classpath — that mismatch silently compiled a module with no dependencies at all.
     */
    private static final String FORMAT_KEY = "format";
    private static final String FORMAT = "2";

    private static final Pattern IMPORT = Pattern.compile("The import ([\\w.$]+) cannot be resolved");
    private static final Pattern TYPE = Pattern.compile("The type ([\\w.$]+) cannot be resolved");
    private static final Pattern PACKAGE = Pattern.compile("The package ([\\w.$]+) is not accessible");

    private ClasspathLearner() {
    }

    /** The jars learned for a module, empty when it has never been calibrated. */
    static List<String> extras(Path cacheDir, String module) {
        Properties properties = load(cacheDir);
        String value = properties.getProperty(module, "");
        if (value.isBlank()) {
            return List.of();
        }
        List<String> entries = new ArrayList<>();
        for (String entry : value.split(";")) {
            if (!entry.isBlank()) {
                entries.add(entry);
            }
        }
        return List.copyOf(entries);
    }

    /** Whether this module has a usable calibration: current shape, and not an entry from the old format. */
    static boolean isCalibrated(Path cacheDir, String module) {
        Properties properties = load(cacheDir);
        if (!FORMAT.equals(properties.getProperty(FORMAT_KEY, ""))) {
            return false;
        }
        return properties.containsKey(module);
    }

    /** Forgets a module's calibration, so the next build derives it again instead of trusting a wrong one. */
    static void forget(Path cacheDir, String module) {
        Properties properties = load(cacheDir);
        if (properties.remove(module) == null && properties.isEmpty()) {
            return;
        }
        try {
            Files.createDirectories(cacheDir);
            Path file = cacheDir.resolve(FILE);
            Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
            try (OutputStream out = Files.newOutputStream(temporary)) {
                properties.store(out, "JCodeBuddy learned compile classpaths");
            }
            Files.move(temporary, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
            // The stale entry stays; the union fallback still compiles the module.
        }
    }
    /** Records the learned extras; an empty list records "the fast set sufficed". */
    static void remember(Path cacheDir, String module, Collection<String> jars) {
        Properties properties = load(cacheDir);
        properties.setProperty(FORMAT_KEY, FORMAT);
        properties.setProperty(module, String.join(";", new LinkedHashSet<>(jars)));
        try {
            Files.createDirectories(cacheDir);
            Path file = cacheDir.resolve(FILE);
            Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
            try (OutputStream out = Files.newOutputStream(temporary)) {
                properties.store(out, "JCodeBuddy learned compile classpaths");
            }
            Files.move(temporary, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
            // A lost calibration costs one more slow build, never correctness.
        }
    }

    /**
     * The packages the module's sources import.
     *
     * <p>Used as the calibration's seed: the classpath a module can legitimately need is bounded by what it
     * imports, and everything else the IDE puts on it is other modules' dependencies leaking into the reactor
     * model. A wildcard import names the package directly; a static import names a member, whose class sits two
     * segments up.</p>
     */
    static Set<String> importedPackages(Collection<Path> files) {
        Set<String> packages = new LinkedHashSet<>();
        for (Path file : files) {
            String text;
            try {
                text = Files.readString(file, java.nio.charset.StandardCharsets.UTF_8);
            } catch (IOException unreadable) {
                continue;
            }
            int index = 0;
            while ((index = text.indexOf("import ", index)) >= 0) {
                int start = index + "import ".length();
                boolean isStatic = text.startsWith("static ", start);
                if (isStatic) {
                    start += "static ".length();
                }
                int end = text.indexOf(';', start);
                if (end < 0) {
                    break;
                }
                String name = text.substring(start, end).trim();
                index = end;
                if (name.isEmpty() || name.contains(" ") || name.contains("(")) {
                    continue;
                }
                if (name.endsWith(".*")) {
                    packages.add(name.substring(0, name.length() - 2));
                    continue;
                }
                String withoutType = stripLast(name, isStatic ? 2 : 1);
                if (isStatic) {
                    // `import static a.b.Outer.Inner.member` leaves the outer type as the last segment; the
                    // package is above it. A lower-case segment is already a package.
                    int dot = withoutType.lastIndexOf('.');
                    if (dot > 0 && Character.isUpperCase(withoutType.charAt(dot + 1))) {
                        withoutType = withoutType.substring(0, dot);
                    }
                }
                if (!withoutType.isEmpty()) {
                    packages.add(withoutType);
                }
            }
        }
        return packages;
    }

    private static String stripLast(String name, int segments) {
        String remainder = name;
        for (int index = 0; index < segments; index++) {
            int dot = remainder.lastIndexOf('.');
            if (dot <= 0) {
                return "";
            }
            remainder = remainder.substring(0, dot);
        }
        return remainder;
    }

    /**
     * The packages the compiler could not resolve, from its own diagnostics.
     *
     * <p>{@code The import dagger cannot be resolved} names the package itself; {@code The import
     * com.foo.Bar cannot be resolved} and {@code The type org.bson.types.ObjectId cannot be resolved} name a type,
     * whose package is everything before the last dot.</p>
     */
    static Set<String> missingPackages(Collection<String> errors) {
        Set<String> packages = new LinkedHashSet<>();
        for (String error : errors) {
            if (error == null) {
                continue;
            }
            Matcher importMatcher = IMPORT.matcher(error);
            if (importMatcher.find()) {
                addPackage(packages, importMatcher.group(1));
                continue;
            }
            Matcher typeMatcher = TYPE.matcher(error);
            if (typeMatcher.find()) {
                addPackage(packages, typeMatcher.group(1));
                continue;
            }
            Matcher packageMatcher = PACKAGE.matcher(error);
            if (packageMatcher.find()) {
                packages.add(packageMatcher.group(1));
            }
        }
        return packages;
    }

    private static void addPackage(Set<String> packages, String name) {
        int lastDot = name.lastIndexOf('.');
        if (lastDot > 0) {
            packages.add(name.substring(0, lastDot));
        } else {
            packages.add(name);
        }
    }

    /**
     * The candidate jars that contain at least one of the given packages. Entries that are not files (output
     * directories, a JDK home) are skipped: they are cheap to scan already and the fast set may need them.
     */
    static List<String> jarsProviding(Collection<String> packages, Collection<String> candidates) {
        if (packages.isEmpty()) {
            return List.of();
        }
        List<String> found = new ArrayList<>();
        for (String candidate : new LinkedHashSet<>(candidates)) {
            Path path = Path.of(candidate);
            if (!Files.isRegularFile(path) || !candidate.toLowerCase().endsWith(".jar")) {
                continue;
            }
            if (provides(path, packages)) {
                found.add(candidate);
            }
        }
        return List.copyOf(found);
    }

    private static boolean provides(Path jar, Collection<String> packages) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (String packageName : packages) {
                String prefix = packageName.replace('.', '/') + "/";
                boolean present = zip.stream().anyMatch(entry -> contains(entry, prefix));
                if (present) {
                    return true;
                }
            }
        } catch (IOException unreadable) {
            return false;
        }
        return false;
    }

    private static boolean contains(ZipEntry entry, String prefix) {
        String name = entry.getName();
        return !entry.isDirectory() && name.startsWith(prefix) && name.endsWith(".class");
    }

    private static Properties load(Path cacheDir) {
        Properties properties = new Properties();
        Path file = cacheDir.resolve(FILE);
        if (!Files.isRegularFile(file)) {
            return properties;
        }
        try (InputStream in = Files.newInputStream(file)) {
            properties.load(in);
        } catch (IOException unreadable) {
            // Treat an unreadable store as empty: the next calibration rewrites it.
        }
        return properties;
    }
}
