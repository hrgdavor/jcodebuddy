package hr.hrg.jetbrains.jcodebuddy.incremental;

import com.intellij.notification.NotificationType;
import com.intellij.openapi.components.PathMacroManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.roots.CompilerModuleExtension;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.OrderEnumerator;
import com.intellij.openapi.roots.OrderRootType;
import com.intellij.openapi.roots.SourceFolder;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VfsUtilCore;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Reads the IDE's imported project model — Java source roots, compiler outputs and per-module
 * classpaths — which are the build's only source of compilation inputs.
 *
 * <p>Extracted from {@link IncrementalBuildService}. The rule this class exists to serve (AGENTS.md § 2): the
 * incremental compiler never invokes Maven and never asks a build tool for a classpath. Its classpath is the
 * IDE's imported Maven module model, read per module, plus the reactor's own output directories. A Maven
 * invocation per module is slow exactly where it hurts and can be <i>wrong</i> where the IDE is right — on
 * {@code nexios-server} the installed sibling snapshot resolved a different Jackson generation than the
 * reactor build, and the compiler reported errors Maven never showed.</p>
 *
 * <p>Everything here reads the model IntelliJ imported; nothing shells out, and a failure to read a module
 * (no compiler output configured, an unreadable generated-sources directory) is reported and skipped, never
 * papered over with a made-up location.</p>
 */
final class ModuleModelReader {

    private final IncrementalBuildService service;
    /** Modules already reported for having no compiler output, so a roots refresh warns once. */
    private final Set<String> missingOutputModules = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** The JUnit 5 jars, resolved once per build. */
    private List<String> cachedTestJars;

    ModuleModelReader(IncrementalBuildService service) {
        this.service = service;
    }

    List<IncrementalBuildService.SourceRoot> collectSourceRoots() {
        List<IncrementalBuildService.SourceRoot> roots = new ArrayList<>();
        for (Module module : modulesInDependencyOrder()) {
            List<IncrementalBuildService.SourceRoot> moduleRoots = new ArrayList<>();
            for (ContentEntry entry : ModuleRootManager.getInstance(module).getContentEntries()) {
                for (SourceFolder folder : entry.getSourceFolders()) {
                    VirtualFile root = folder.getFile();
                    if (root == null || !root.isDirectory()) {
                        continue;
                    }
                    boolean test = folder.isTestSource();
                    Path output = outputFor(module, test);
                    if (output == null) {
                        continue;
                    }
                    IncrementalBuildService.SourceRoot source =
                            new IncrementalBuildService.SourceRoot(module,
                                    Path.of(root.getPath()).toAbsolutePath().normalize(), output, test);
                    moduleRoots.add(source);
                    service.log("Source root [" + module.getName() + "] " + source.root()
                            + (test ? " (test)" : "") + " -> " + output);
                }
            }
            addGeneratedSourceRoots(module, moduleRoots);
            moduleRoots.sort(Comparator.comparing(IncrementalBuildService.SourceRoot::test));
            roots.addAll(moduleRoots);
        }
        return List.copyOf(roots);
    }

    /**
     * Adds the directories Maven's annotation processors write sources into.
     *
     * <p>{@code target/generated-sources/annotations} (and any sibling a processor uses) is a real source root for the
     * Maven build, but not usually an IntelliJ source folder. A class that refers to a generated type — a Dagger
     * component, a builder, a generated field — therefore failed here with "cannot be resolved" while Maven compiled
     * it fine, because the generated source was never part of the compile.</p>
     *
     * <p>Only directories that already exist under the module's content roots are added, so nothing is invented
     * before a processor has run; a generated source root discovered by the IDE is skipped by path.</p>
     */
    private void addGeneratedSourceRoots(Module module, List<IncrementalBuildService.SourceRoot> moduleRoots) {
        Path output = outputFor(module, false);
        if (output == null) {
            return;
        }
        Set<Path> known = new LinkedHashSet<>();
        for (IncrementalBuildService.SourceRoot root : moduleRoots) {
            known.add(root.root());
        }
        for (VirtualFile contentRoot : ModuleRootManager.getInstance(module).getContentRoots()) {
            Path base = Path.of(contentRoot.getPath()).toAbsolutePath().normalize();
            Path generated = base.resolve("target").resolve("generated-sources");
            if (!Files.isDirectory(generated)) {
                continue;
            }
            try (Stream<Path> children = Files.list(generated)) {
                for (Path child : children.toList()) {
                    if (!Files.isDirectory(child)) {
                        continue;
                    }
                    Path root = child.toAbsolutePath().normalize();
                    if (!known.add(root)) {
                        continue;
                    }
                    moduleRoots.add(new IncrementalBuildService.SourceRoot(module, root, output, false));
                    service.log("Generated source root [" + module.getName() + "] " + root + " -> " + output);
                }
            } catch (IOException ignored) {
                // An unreadable generated-sources directory contributes nothing.
            }
        }
    }

    /**
     * Topological module order: a dependency is visited before the module that needs its output. This is
     * what makes an initial multi-module compile work when IntelliJ has no previous class output.
     */
    private List<Module> modulesInDependencyOrder() {
        List<Module> ordered = new ArrayList<>();
        Map<Module, Boolean> visiting = new HashMap<>();
        for (Module module : ModuleManager.getInstance(service.project).getModules()) {
            visit(module, visiting, ordered);
        }
        return ordered;
    }

    private void visit(Module module, Map<Module, Boolean> visiting, List<Module> ordered) {
        Boolean state = visiting.get(module);
        if (state != null) {
            return; // already ordered, or a cycle; a cycle cannot improve on one pass
        }
        visiting.put(module, Boolean.TRUE);
        for (Module dependency : ModuleRootManager.getInstance(module).getDependencies()) {
            visit(dependency, visiting, ordered);
        }
        ordered.add(module);
    }

    /**
     * The cross-module dependency graph, read from the same {@code ModuleRootManager} dependencies the
     * topological order above walks: for every module, the modules that (transitively) depend on it.
     * Built on demand — only the API-change path asks — so a roots refresh is reflected without any
     * cache to invalidate. Non-module dependencies (libraries) contribute no edges: nothing in the
     * reactor can change them.
     */
    ModuleDependencyGraph moduleDependencyGraph() {
        Map<String, Set<String>> direct = new LinkedHashMap<>();
        for (Module module : ModuleManager.getInstance(service.project).getModules()) {
            for (Module dependency : ModuleRootManager.getInstance(module).getDependencies()) {
                direct.computeIfAbsent(dependency.getName(), ignored -> new LinkedHashSet<>())
                        .add(module.getName());
            }
        }
        return ModuleDependencyGraph.fromDirectDependents(direct);
    }

    /**
     * A module's compiler output, read from the IntelliJ module model instead of from the file system.
     *
     * <p>{@link CompilerModuleExtension#getCompilerOutputPath()} answers with a {@link VirtualFile}, and the
     * platform resolves one only for a directory that already exists — {@code VirtualFileUrls.getVirtualFile(url)}
     * returns {@code null} when the output directory is missing. Right after a clean, or on the first project open
     * before anything has been built, every configured output directory is missing, so that getter answers
     * {@code null} for a module whose output is configured perfectly well. Treating that as "no output" is what
     * made this plugin compile a second class tree into {@code <project>/out/test/<module>} while IntelliJ and
     * Maven used the configured output. The URL getters are part of the model: they answer where IntelliJ would
     * write — inherited output included — whether or not the directory exists yet. The directory is created here,
     * so a first compile after a clean has somewhere to go instead of the caller inventing a location.</p>
     *
     * @return the module's output directory, or {@code null} when nothing is configured and the root must be
     *         skipped rather than written to a made-up directory
     */
    private Path outputFor(Module module, boolean test) {
        CompilerModuleExtension extension = CompilerModuleExtension.getInstance(module);
        String url = extension == null ? null
                : test ? extension.getCompilerOutputUrlForTests() : extension.getCompilerOutputUrl();
        if (url == null || url.isBlank()) {
            warnMissingCompilerOutput(module);
            return null;
        }
        String expanded = PathMacroManager.getInstance(module).expandPath(url);
        Path output = Path.of(VfsUtilCore.urlToPath(expanded)).toAbsolutePath().normalize();
        try {
            Files.createDirectories(output);
        } catch (IOException failed) {
            service.log("Cannot create compiler output " + output + " for module [" + module.getName() + "]: " + failed);
            warnMissingCompilerOutput(module);
            return null;
        }
        missingOutputModules.remove(module.getName());
        return output;
    }

    /** One warning per module: a roots refresh re-collects the same roots and must not repeat it. */
    private void warnMissingCompilerOutput(Module module) {
        if (!missingOutputModules.add(module.getName())) {
            return;
        }
        String message = "Module [" + module.getName() + "] has no usable compiler output (none configured, or "
                + "the directory cannot be created), so this plugin skips its Java sources. Set Project "
                + "Structure | Modules | " + module.getName() + " | Compiler output, then Refresh Roots.";
        service.log(message);
        service.notify(message, NotificationType.WARNING);
    }

    /**
     * The JUnit 5 jars of the local Maven repository, for a test root.
     *
     * <p>This IDE model reports a module's production dependencies only — the union classpath contains JUnit 4 and
     * no {@code junit-jupiter} — so a test root cannot resolve {@code Test} and every test file fails. The test-scope
     * artifacts are therefore read from {@code ~/.m2}, newest version per artifact: api, engine, params, platform and
     * the two small API dependencies they need.</p>
     */
    List<String> testScopedJars() {
        if (cachedTestJars != null) {
            return cachedTestJars;
        }
        List<String> jars = new ArrayList<>();
        String home = System.getProperty("user.home", "");
        if (home.isEmpty()) {
            cachedTestJars = List.of();
            return cachedTestJars;
        }
        Path repository = Path.of(home, ".m2", "repository");
        for (String group : List.of("org/junit/jupiter", "org/junit/platform", "org/opentest4j", "org/apiguardian")) {
            Path groupPath = repository.resolve(group);
            if (!Files.isDirectory(groupPath)) {
                continue;
            }
            List<Path> artifacts;
            try (var walk = Files.walk(groupPath, 2)) {
                artifacts = walk.filter(Files::isDirectory).toList();
            } catch (IOException unreadable) {
                continue;
            }
            for (Path artifact : artifacts) {
                List<Path> versions;
                try (var walk = Files.list(artifact)) {
                    versions = new ArrayList<>(walk.filter(Files::isDirectory).toList());
                } catch (IOException unreadable) {
                    continue;
                }
                versions.sort(java.util.Comparator.comparing((Path version) -> version.getFileName().toString())
                        .reversed());
                for (Path version : versions) {
                    Path chosen = null;
                    try (var walk = Files.list(version)) {
                        for (Path candidate : walk.toList()) {
                            String name = candidate.getFileName().toString();
                            if (name.endsWith(".jar") && !name.contains("-sources") && !name.contains("-javadoc")) {
                                chosen = candidate;
                                break;
                            }
                        }
                    } catch (IOException unreadable) {
                        continue;
                    }
                    if (chosen != null) {
                        jars.add(chosen.toString());
                        break;
                    }
                }
            }
        }
        cachedTestJars = List.copyOf(jars);
        return cachedTestJars;
    }

    Set<String> classpathFor(Module module) {
        Set<String> entries = new LinkedHashSet<>();
        OrderEnumerator.orderEntries(module).recursively().forEach(entry -> {
            for (VirtualFile file : entry.getFiles(OrderRootType.CLASSES)) {
                entries.add(physicalPath(file));
            }
            return true;
        });
        return entries;
    }

    /** The classpath each module has right now, for detecting that a Maven reload actually changed it. */
    Map<String, String> classpathFingerprints() {
        Map<String, String> fingerprints = new LinkedHashMap<>();
        for (List<IncrementalBuildService.SourceRoot> group : service.sourceGroups()) {
            Module module = group.get(0).module();
            fingerprints.putIfAbsent(module.getName(),
                    String.join(File.pathSeparator, classpathFor(module)));
        }
        return fingerprints;
    }

    /**
     * The directory that holds a source root's module POM: the nearest ancestor with a {@code pom.xml}, never
     * above the project root. That directory is where the module's classpath lock belongs.
     */
    Path moduleDirectory(Path sourceRoot) {
        Path projectRoot = service.projectRoot;
        if (projectRoot == null) {
            return null;
        }
        Path directory = sourceRoot.toAbsolutePath().normalize();
        while (directory != null && directory.startsWith(projectRoot)) {
            if (Files.isRegularFile(directory.resolve("pom.xml"))) {
                return directory;
            }
            directory = directory.getParent();
        }
        return null;
    }

    /**
     * Writes the exact classpath this build hands ECJ, so a CLI bench can replay the same environment:
     * <pre>
     * bun scripts/compile-bench.js --source-root ... --classpath-file .../compile-classpath.txt
     * </pre>
     * It is a diagnostic aid, never build input, and a failure to write it is ignored.
     */
    void writeClasspathDump(List<String> classpath) {
        Path projectRoot = service.projectRoot;
        if (projectRoot == null) {
            return;
        }
        try {
            Path dir = projectRoot.resolve(".jcodebuddy").resolve("cache").resolve("incremental-build");
            Files.createDirectories(dir);
            Files.write(dir.resolve("compile-classpath.txt"), classpath,
                    java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException ignored) {
            // Diagnostic aid only: a missing dump must not affect a build.
        }
    }

    /**
     * IntelliJ represents a JAR root as {@code .../foo.jar!/}; the compiler and {@link File}
     * need the physical {@code .../foo.jar} path. Passing the virtual path made every Maven JAR look
     * missing and kept it out of the ECJ index.
     */
    private static String physicalPath(VirtualFile file) {
        String path = file.getPath();
        int jarRoot = path.indexOf("!/");
        return jarRoot >= 0 ? path.substring(0, jarRoot) : path;
    }

    /**
     * Default logging is deliberately compact: a per-module count only. The full entry list is available
     * on demand through the <b>Detailed Classpath</b> toolbar action.
     */
    void logClasspathSummary(Module module, Set<String> entries) {
        Counts counts = classpathCounts(entries);
        service.log("Classpath [" + module.getName() + "]: entries=" + entries.size()
                + ", jars=" + counts.jars + ", dirs=" + counts.directories
                + ", missing=" + counts.missing);
    }

    void logDetailedClasspath(Module module, Set<String> entries) {
        Counts counts = new Counts();
        service.log("Classpath [" + module.getName() + "] " + entries.size() + " entries:");
        for (String entry : entries) {
            service.log("  " + classpathKind(entry, counts) + " " + entry);
        }
        service.log("Classpath summary [" + module.getName() + "]: jars=" + counts.jars
                + ", dirs=" + counts.directories + ", missing=" + counts.missing);
    }

    private Counts classpathCounts(Set<String> entries) {
        Counts counts = new Counts();
        for (String entry : entries) {
            classpathKind(entry, counts);
        }
        return counts;
    }

    private static String classpathKind(String entry, Counts counts) {
        Path path;
        try {
            path = Path.of(entry);
        } catch (RuntimeException malformed) {
            counts.missing++;
            return "MISSING";
        }
        if (Files.isDirectory(path)) {
            counts.directories++;
            return "DIR";
        }
        if (Files.isRegularFile(path)) {
            counts.jars++;
            return "JAR";
        }
        counts.missing++;
        return "MISSING";
    }

    private static final class Counts {
        private int jars;
        private int directories;
        private int missing;
    }
}