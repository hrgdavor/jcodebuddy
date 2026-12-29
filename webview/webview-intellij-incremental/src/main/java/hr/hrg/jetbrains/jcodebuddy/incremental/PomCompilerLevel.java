// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jetbrains.jcodebuddy.incremental;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
 * question with a different answer: the level is a property the module's build states directly in its POM,
 * IntelliJ's import merely copies it, and reading the committed XML is neither a Maven invocation nor a classpath
 * lookup — {@code Diagnose} is already allowed to read POM files. It is also the level the real {@code mvn
 * compile} honours, which is what an incremental compiler standing in for that build must reproduce. The
 * IDE-model alternative ({@code LanguageLevelUtil.getEffectiveLanguageLevel}) would drag in the Java plugin's API
 * on the compile classpath and could not be unit-tested without a platform fixture; the POM reading below is pure
 * and tested.</p>
 *
 * <p><strong>What this reads.</strong> Both places a Maven build states the compiler level, in the order Maven
 * itself merges them:</p>
 * <ul>
 *   <li>the {@code maven.compiler.*} properties — {@code maven.compiler.release}, falling back to
 *       {@code maven.compiler.source} with {@code maven.compiler.target} for the bytecode; and</li>
 *   <li>the {@code maven-compiler-plugin}'s own {@code <configuration>} — {@code <release>}, {@code <source>},
 *       {@code <target>} — from a direct {@code <build><plugins>} declaration or from {@code <pluginManagement>},
 *       in the module's POM or any parent's.</li>
 * </ul>
 *
 * <p>A plugin configuration value overrides the property default for the same parameter — that is how Maven
 * merges them — so within one parameter the nearest POM's plugin configuration wins, then the nearer POMs'
 * properties; a direct declaration in one POM beats that POM's own {@code pluginManagement} entry. {@code
 * maven.compiler.release} / {@code <release>} set source, compliance and target together, as {@code --release}
 * does, and win over {@code source}/{@code target} whenever present. A property or configuration value may
 * reference another ({@code <source>${java.version}</source>}), resolved against the chain's collected
 * properties; a reference that stays unresolved makes that value absent rather than guessed. The
 * {@code <profiles>} section is stripped first, so neither a property nor a configuration in an inactive profile
 * can stand in for the module's real level — profile activation is not evaluated, which is the conservative
 * direction: a level stated only inside a profile is missed, never wrongly applied.</p>
 *
 * <p>The history of the second half is the reason it exists. The first version of this reader honoured only the
 * properties; a server checkout (2026-12-20) stated its level solely as {@code <source>${java.version}</source>} /
 * {@code <target>${java.version}</target>} inside the compiler plugin's configuration, with {@code
 * java.version=21} in the parent — so {@code mvn compile} built at 21 while this plugin emitted Java 25 bytecode
 * for every module. The configuration is part of the build's stated level like any property, and reading it is
 * what made the plugin agree with the build on that project.</p>
 */
final class PomCompilerLevel {

    /**
     * The source and target feature levels a module's POMs declare. They are the same number unless a build
     * deliberately emits older bytecode than its source level. {@code declaredBy} names the POM element the level
     * came from — a {@code maven.compiler.*} property or the compiler plugin's configuration — so the report can
     * say <em>why</em> a module compiles at the level it does.
     */
    record Level(int source, int target, String declaredBy) {
    }

    /** One compiler plugin's stated {@code <configuration>}; a null member is a value that block does not state. */
    private record PluginConfig(String release, String source, String target) {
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

    private static final Pattern BUILD_BLOCK = Pattern.compile("<build>(.*?)</build>", Pattern.DOTALL);

    private static final Pattern PLUGIN_MANAGEMENT =
            Pattern.compile("<pluginManagement>(.*?)</pluginManagement>", Pattern.DOTALL);

    /** One {@code <plugin>} block; plugins never nest, so the first close is this plugin's. */
    private static final Pattern PLUGIN_BLOCK = Pattern.compile("<plugin>(.*?)</plugin>", Pattern.DOTALL);

    /** The artifact that makes a {@code <plugin>} block the compiler's; groupId is usually omitted. */
    private static final Pattern COMPILER_ARTIFACT =
            Pattern.compile("<artifactId>\\s*maven-compiler-plugin\\s*</artifactId>");

    private static final Pattern CONFIGURATION_BLOCK =
            Pattern.compile("<configuration>(.*?)</configuration>", Pattern.DOTALL);

    /** Per-execution configuration: stripped before the plugin-level one is read, so an execution's {@code
     *  <configuration>} cannot stand in for the level the plugin states for every compile. */
    private static final Pattern EXECUTIONS_BLOCK = Pattern.compile("<executions>.*?</executions>", Pattern.DOTALL);

    private static final Pattern RELEASE_TAG = Pattern.compile("<release>\\s*([^<]*?)\\s*</release>");

    private static final Pattern SOURCE_TAG = Pattern.compile("<source>\\s*([^<]*?)\\s*</source>");

    private static final Pattern TARGET_TAG = Pattern.compile("<target>\\s*([^<]*?)\\s*</target>");

    private PomCompilerLevel() {
    }

    /**
     * The level the module's POM chain declares for the compiler, or {@code null} when the chain states no level
     * this reader resolves — neither a {@code maven.compiler.*} property nor a compiler-plugin configuration
     * value, or a value whose reference is not in the chain. {@code null} is the caller's cue to compile at the
     * reactor default.
     *
     * @param moduleDirectory the directory holding the module's {@code pom.xml}, as {@link ClasspathLock} takes it
     */
    static Level javaLevel(Path moduleDirectory) {
        List<Path> poms = ClasspathLock.pomFiles(moduleDirectory);
        Map<String, String> properties = collectProperties(poms);
        // Nearest POM first, so the first resolved value of a parameter is the one the build merges last.
        List<PluginConfig> configs = pluginConfigs(poms);

        String pluginRelease = firstConfigValue(configs, "release", properties);
        String propertyRelease = nonEmpty(resolve(properties.get("maven.compiler.release"), properties));
        Integer release = feature(firstNonNull(pluginRelease, propertyRelease));
        if (release != null) {
            return new Level(release, release,
                    pluginRelease != null ? "maven-compiler-plugin <release>" : "maven.compiler.release");
        }

        String pluginSource = firstConfigValue(configs, "source", properties);
        String propertySource = nonEmpty(resolve(properties.get("maven.compiler.source"), properties));
        Integer source = feature(firstNonNull(pluginSource, propertySource));
        if (source == null) {
            return null;
        }
        String pluginTarget = firstConfigValue(configs, "target", properties);
        String propertyTarget = nonEmpty(resolve(properties.get("maven.compiler.target"), properties));
        Integer target = feature(firstNonNull(pluginTarget, propertyTarget));
        String declaredBy = pluginSource != null ? "maven-compiler-plugin <source>" : "maven.compiler.source";
        return new Level(source, target != null ? target : source, declaredBy);
    }

    /**
     * Every project-level property across the chain, the module's own winning over its parents' the way an
     * effective POM resolves. {@code pomFiles} lists the module first, so the walk goes from the most distant
     * ancestor inward and a nearer value replaces the one it overrides.
     */
    private static Map<String, String> collectProperties(List<Path> poms) {
        Map<String, String> merged = new LinkedHashMap<>();
        for (int index = poms.size() - 1; index >= 0; index--) {
            String content = readPom(poms.get(index));
            if (content == null) {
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
     * The compiler plugin's {@code <configuration>} per POM in the chain, nearest first: a direct
     * {@code <build><plugins>} declaration and the POM's {@code <pluginManagement>} entry, the direct one merged
     * over the managed one the way Maven merges them (the direct value wins per parameter). A POM that states
     * nothing contributes nothing.
     */
    private static List<PluginConfig> pluginConfigs(List<Path> poms) {
        List<PluginConfig> configs = new ArrayList<>();
        for (Path pom : poms) {
            String content = readPom(pom);
            if (content == null) {
                continue;
            }
            content = PROFILES_BLOCK.matcher(content).replaceAll("");
            Matcher build = BUILD_BLOCK.matcher(content);
            String buildSection = build.find() ? build.group(1) : "";
            Matcher managed = PLUGIN_MANAGEMENT.matcher(buildSection);
            String managedSection = managed.find() ? managed.group(1) : "";
            String directSection = managedSection.isEmpty()
                    ? buildSection
                    : PLUGIN_MANAGEMENT.matcher(buildSection).replaceAll("");
            PluginConfig merged = merge(configIn(directSection), configIn(managedSection));
            if (merged != null) {
                configs.add(merged);
            }
        }
        return configs;
    }

    /** The compiler plugin's configuration in one section, or {@code null} when the section states none. */
    private static PluginConfig configIn(String section) {
        PluginConfig merged = null;
        Matcher plugin = PLUGIN_BLOCK.matcher(section);
        while (plugin.find()) {
            String block = plugin.group(1);
            if (!COMPILER_ARTIFACT.matcher(block).find()) {
                continue;
            }
            Matcher configuration = CONFIGURATION_BLOCK.matcher(EXECUTIONS_BLOCK.matcher(block).replaceAll(""));
            if (!configuration.find()) {
                continue;
            }
            merged = merge(merged, new PluginConfig(
                    tag(configuration.group(1), RELEASE_TAG),
                    tag(configuration.group(1), SOURCE_TAG),
                    tag(configuration.group(1), TARGET_TAG)));
        }
        return merged;
    }

    /** One {@code <tag>} value from a configuration block, trimmed, or {@code null} when the block omits it. */
    private static String tag(String configuration, Pattern pattern) {
        Matcher match = pattern.matcher(configuration);
        return match.find() ? nonEmpty(match.group(1)) : null;
    }

    /** {@code left} over {@code right} per parameter; {@code null} when both are absent, so a POM without the
     *  plugin contributes no entry to the chain walk. */
    private static PluginConfig merge(PluginConfig left, PluginConfig right) {
        if (left == null) {
            return right;
        }
        if (right == null) {
            return left;
        }
        return new PluginConfig(
                firstNonNull(left.release(), right.release()),
                firstNonNull(left.source(), right.source()),
                firstNonNull(left.target(), right.target()));
    }

    /** The first configuration, nearest first, that states {@code parameter} with a value the chain resolves. */
    private static String firstConfigValue(List<PluginConfig> configs, String parameter,
            Map<String, String> properties) {
        for (PluginConfig config : configs) {
            String raw = switch (parameter) {
                case "release" -> config.release();
                case "source" -> config.source();
                default -> config.target();
            };
            String resolved = nonEmpty(resolve(raw, properties));
            if (resolved != null) {
                return resolved;
            }
        }
        return null;
    }

    private static String readPom(Path pom) {
        try {
            return Files.readString(pom, StandardCharsets.UTF_8);
        } catch (IOException unreadable) {
            return null;
        }
    }

    private static String firstNonNull(String first, String second) {
        return first != null ? first : second;
    }

    private static String nonEmpty(String value) {
        return value == null || value.isEmpty() ? null : value;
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
