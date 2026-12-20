// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jetbrains.jcodebuddy.incremental;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the Java level a module's Maven build compiles at, from the module's {@code pom.xml} and its
 * {@code <parent>} chain — the very files {@link ClasspathLock} hashes for staleness. The incremental compiler
 * used to emit Java 25 bytecode and admit Java 25 syntax for every module whatever its build declared, so a
 * module Maven compiles at 17 got class files no Java 17 JVM could load and syntax the build would reject.
 *
 * <p><strong>Why the POM and not the IDE's module model.</strong> The plugin's rule is to read the IDE's imported
 * model and never invoke Maven, and that rule is about the <em>classpath</em>, where the IDE has already resolved
 * correctly and a Maven lookup was measured to be both slower and wrong. The language level is a different
 * question with a different answer: the level is a property the module's build states directly in its POM
 * ({@code maven.compiler.release}, falling back to {@code source}/{@code target}), IntelliJ's import merely copies
 * it, and reading the committed XML is neither a Maven invocation nor a classpath lookup — {@code Diagnose} is
 * already allowed to read POM files. It is also the level the real {@code mvn compile} honours, which is what an
 * incremental compiler standing in for that build must reproduce. The IDE-model alternative
 * ({@code LanguageLevelUtil.getEffectiveLanguageLevel}) would drag in the Java plugin's API on the compile
 * classpath and could not be unit-tested without a platform fixture; the POM reading below is pure and tested.</p>
 *
 * <p><strong>What this reads, and what it deliberately does not.</strong> Only literal or ${...}-resolvable
 * properties are honoured: {@code maven.compiler.release} wins when present (it sets source, compliance and target
 * together, as {@code --release} does), otherwise {@code maven.compiler.source} with {@code maven.compiler.target}
 * for the bytecode. A property may reference another ({@code <maven.compiler.release>${java.version}</maven.compiler.release>}),
 * resolved against the chain's collected properties; a reference that stays unresolved makes the whole level
 * unresolved rather than guessed. The {@code <profiles>} section is stripped first, so a property in an inactive
 * profile cannot override the module's real level. The compiler-plugin's own {@code <configuration>}
 * ({@code <release>/<source>/<target>} inside a {@code maven-compiler-plugin} block) is <em>not</em> parsed — a
 * module that states its level only there is reported as no level and compiles at the reactor default, which is
 * the safe direction (never stricter than the build, and the same as before this reader existed).</p>
 */
final class PomCompilerLevel {

    /**
     * The source and target feature levels a module's POMs declare. They are the same number unless a build
     * deliberately emits older bytecode than its source level.
     */
    record Level(int source, int target) {
    }

    /** The project-level properties section; {@code <profiles>} is removed before this runs, so this is the module's own. */
    private static final Pattern PROPERTIES_BLOCK =
            Pattern.compile("<properties>(.*?)</properties>", Pattern.DOTALL);

    /** The profiles section, stripped so an inactive profile's properties cannot stand in for the module's level. */
    private static final Pattern PROFILES_BLOCK =
            Pattern.compile("<profiles>.*?</profiles>", Pattern.DOTALL);

    /** One {@code <key>value</key>} pair; the key cannot open with {@code <}, {@code ?} or {@code !}, so comments
     *  and the XML declaration are never mistaken for a property. */
    private static final Pattern PROPERTY =
            Pattern.compile("<([^<?!][^>]*?)>([^<]*)</\\1>");

    private static final Pattern REFERENCE = Pattern.compile("\\$\\{([^}]+)}");

    /** A property chain can reference another property in turn; this bounds the chase before giving up. */
    private static final int MAX_RESOLUTION_PASSES = 10;

    private PomCompilerLevel() {
    }

    /**
     * The level the module's POM chain declares for the compiler, or {@code null} when the chain states no level
     * this reader resolves — no {@code maven.compiler.*} property, or one whose value is not a Java version or
     * references something not in the chain. {@code null} is the caller's cue to compile at the reactor default.
     *
     * @param moduleDirectory the directory holding the module's {@code pom.xml}, as {@link ClasspathLock} takes it
     */
    static Level javaLevel(Path moduleDirectory) {
        Map<String, String> properties = collectProperties(ClasspathLock.pomFiles(moduleDirectory));
        Integer release = feature(resolve(properties.get("maven.compiler.release"), properties));
        if (release != null) {
            return new Level(release, release);
        }
        Integer source = feature(resolve(properties.get("maven.compiler.source"), properties));
        if (source != null) {
            Integer target = feature(resolve(properties.get("maven.compiler.target"), properties));
            return new Level(source, target != null ? target : source);
        }
        return null;
    }

    /**
     * Every project-level property across the chain, the module's own winning over its parents' the way an
     * effective POM resolves. {@code pomFiles} lists the module first, so the walk goes from the most distant
     * ancestor inward and a nearer value replaces the one it overrides.
     */
    private static Map<String, String> collectProperties(List<Path> poms) {
        Map<String, String> merged = new LinkedHashMap<>();
        for (int index = poms.size() - 1; index >= 0; index--) {
            String content;
            try {
                content = Files.readString(poms.get(index), StandardCharsets.UTF_8);
            } catch (IOException unreadable) {
                // A POM this reader cannot read contributes nothing; the level stays whatever nearer POMs say.
                continue;
            }
            content = PROFILES_BLOCK.matcher(content).replaceAll("");
            Matcher block = PROPERTIES_BLOCK.matcher(content);
            while (block.find()) {
                Matcher property = PROPERTY.matcher(block.group(1));
                while (property.find()) {
                    merged.put(property.group(1), property.group(2).trim());
                }
            }
        }
        return merged;
    }

    /**
     * Substitutes every {@code ${...}} reference from {@code properties}, bounded by {@link #MAX_RESOLUTION_PASSES}
     * so a cycle cannot spin. A reference with no matching property is left in place, which makes the whole value
     * unresolved ({@code null}) rather than silently dropped or guessed.
     */
    private static String resolve(String value, Map<String, String> properties) {
        if (value == null) {
            return null;
        }
        String current = value.trim();
        for (int pass = 0; pass < MAX_RESOLUTION_PASSES && current.indexOf("${") >= 0; pass++) {
            Matcher reference = REFERENCE.matcher(current);
            StringBuilder resolved = new StringBuilder();
            boolean replaced = false;
            while (reference.find()) {
                String replacement = properties.get(reference.group(1));
                if (replacement == null) {
                    reference.appendReplacement(resolved, Matcher.quoteReplacement(reference.group()));
                } else {
                    reference.appendReplacement(resolved, Matcher.quoteReplacement(replacement));
                    replaced = true;
                }
            }
            reference.appendTail(resolved);
            String next = resolved.toString();
            if (!replaced || next.equals(current)) {
                break;
            }
            current = next;
        }
        return current.contains("${") ? null : current;
    }

    /** {@code 1.8} to 8, {@code 17} to 17; {@code null} when the text is not a Java version number at all. */
    private static Integer feature(String version) {
        if (version == null) {
            return null;
        }
        String value = version.trim();
        try {
            if (value.startsWith("1.")) {
                return Integer.parseInt(value.substring(2));
            }
            return Integer.parseInt(value);
        } catch (NumberFormatException notANumber) {
            return null;
        }
    }
}