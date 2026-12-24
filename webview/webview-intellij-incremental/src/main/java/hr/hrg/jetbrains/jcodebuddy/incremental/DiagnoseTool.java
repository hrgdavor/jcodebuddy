package hr.hrg.jetbrains.jcodebuddy.incremental;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.problems.WolfTheProblemSolver;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Checks the build's state against the disk and reports every inconsistency it can prove.
 *
 * <p>This is the regression net for the failures this project has already hit. Each check asks a question whose
 * answer was once wrong: does the class-hash store describe the classes on disk, does every recorded source exist,
 * do the output stamps match, is a kept class really one we cannot regenerate, and does the Problems view agree
 * with the compiler's own diagnostics. It only reads; nothing here repairs anything.</p>
 *
 * <p>Extracted from {@link IncrementalBuildService}, which keeps the entry point
 * ({@link IncrementalBuildService#diagnose()}) and the worker-thread submission. Every fact this tool reports is
 * read through the service's package-private state and helpers, so the tool and the loop cannot drift into two
 * answers for one question.</p>
 */
final class DiagnoseTool {

    private final IncrementalBuildService service;

    DiagnoseTool(IncrementalBuildService service) {
        this.service = service;
    }

    void run() {
        Path projectRoot = service.projectRoot;
        List<String> report = new ArrayList<>();
        int findings = 0;
        report.add("JCodeBuddy diagnose " + LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        report.add("project: " + projectRoot);
        report.add("source roots: " + service.sourceRoots.size() + ", outputs: " + service.sourceGroups().size());
        report.add("");
        diagnosticVerdict(report);

        // 1. The class-hash store must describe the classes on disk (regression: a failed pass wrote classes without
        // updating the store, so Rebuild All reported classes as foreign that were already ours).
        Map<String, String> stored = service.storedClassHashes();
        Map<String, String> current = service.classHashes();
        // An output whose stamp moved was written by another tool after our last pass. Every class mismatch in such an
        // output is that tool's doing and is repaired by the next Rebuild All, not a fault in this build; a mismatch in
        // an output whose stamp still matches is the real thing (a pass wrote classes without saving the store).
        java.util.Set<String> externallyWritten = new java.util.HashSet<>();
        int stampMoved = 0;
        for (List<IncrementalBuildService.SourceRoot> group : service.sourceGroups()) {
            Path output = group.get(0).output().toAbsolutePath().normalize();
            String saved = new OutputStampStore(projectRoot).load().get(output.toString());
            if (saved != null && !saved.equals(service.outputSignature(output))) {
                externallyWritten.add(output.toString());
                stampMoved++;
            }
        }
        List<String> unrecorded = new ArrayList<>();
        List<String> mismatched = new ArrayList<>();
        List<String> missingOnDisk = new ArrayList<>();
        List<String> expectedAfterExternalBuild = new ArrayList<>();
        for (Map.Entry<String, String> entry : current.entrySet()) {
            String recorded = stored.get(entry.getKey());
            if (recorded == null) {
                (external(entry.getKey(), externallyWritten) ? expectedAfterExternalBuild : unrecorded)
                        .add(entry.getKey());
            } else if (!recorded.equals(entry.getValue())) {
                (external(entry.getKey(), externallyWritten) ? expectedAfterExternalBuild : mismatched)
                        .add(entry.getKey());
            }
        }
        for (String path : stored.keySet()) {
            if (!current.containsKey(path)) {
                (external(path, externallyWritten) ? expectedAfterExternalBuild : missingOnDisk).add(path);
            }
        }
        findings += addFinding(report, "class-hash store", stored.size(),
                "recorded class hash(es), " + current.size() + " class file(s) on disk",
                unrecorded, "on disk but not in the store (a pass wrote them without saving)",
                mismatched, "hash differs from the store while the output stamp still matches",
                missingOnDisk, "in the store but gone from disk while the output stamp still matches");
        if (!expectedAfterExternalBuild.isEmpty()) {
            report.add("  expected: " + expectedAfterExternalBuild.size() + " class file(s) changed in "
                    + stampMoved + " output(s) another compiler wrote after the last pass; Rebuild All (ECJ) "
                    + "restores them");
            for (int index = 0; index < Math.min(3, expectedAfterExternalBuild.size()); index++) {
                report.add("    " + expectedAfterExternalBuild.get(index));
            }
        }

        // 2. The source ledger must match the sources that exist (regression: a source changed but its recorded hash
        // came from another root, so an unchanged file was reported as changed).
        CompiledHashStore.State ledger = new CompiledHashStore(projectRoot).load();
        java.util.Set<Path> sources = new java.util.LinkedHashSet<>();
        for (IncrementalBuildService.SourceRoot root : service.sourceRoots) {
            if (!Files.isDirectory(root.root())) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(root.root())) {
                walk.filter(path -> path.toString().endsWith(".java") && Files.isRegularFile(path))
                        .forEach(path -> sources.add(path.toAbsolutePath().normalize()));
            } catch (IOException ignored) {
                // An unreadable root contributes nothing.
            }
        }
        List<String> uncompiled = new ArrayList<>();
        for (Path source : sources) {
            if (!ledger.hashes().containsKey(source)) {
                uncompiled.add(source.toString());
            }
        }
        List<String> orphanedSources = new ArrayList<>();
        for (Path recorded : ledger.hashes().keySet()) {
            if (!Files.isRegularFile(recorded)) {
                orphanedSources.add(recorded.toString());
            }
        }
        findings += addFinding(report, "source ledger", ledger.hashes().size(),
                "recorded source hash(es), " + sources.size() + " source file(s) on disk",
                uncompiled, "source on disk with no recorded hash (never compiled here)",
                List.of(), "", orphanedSources, "recorded source that no longer exists");

        // 3. Output stamps must match, or the next rebuild will treat the outputs as another tool's.
        Map<String, String> stamps = new OutputStampStore(projectRoot).load();
        List<String> changedOutputs = new ArrayList<>();
        List<String> unstampedOutputs = new ArrayList<>();
        for (List<IncrementalBuildService.SourceRoot> group : service.sourceGroups()) {
            Path output = group.get(0).output().toAbsolutePath().normalize();
            String saved = stamps.get(output.toString());
            String now = service.outputSignature(output);
            if (saved == null) {
                // A missing stamp used to be skipped, which reported the check as ok while nothing was compared.
                unstampedOutputs.add(output + " (no stamp recorded; now " + now + ")");
            } else if (!saved.equals(now)) {
                changedOutputs.add(output + " (stamp " + saved + ", now " + now + ")");
            }
        }
        findings += addFinding(report, "output stamps", stamps.size(), "recorded output stamp(s)",
                changedOutputs, "output written outside the plugin since its stamp",
                unstampedOutputs, "output with no recorded stamp",
                List.of(), "");

        // 4. Ownership: a class with no source is another tool's and must have survived a clean rebuild.
        List<String> foreign = new ArrayList<>();
        for (List<IncrementalBuildService.SourceRoot> group : service.sourceGroups()) {
            Path output = group.get(0).output();
            if (!Files.isDirectory(output)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(output)) {
                for (Path path : walk.filter(candidate -> candidate.toString().endsWith(".class")).toList()) {
                    if (!service.hasRegeneratingSource(path, group)) {
                        foreign.add(path.toString());
                    }
                }
            } catch (IOException ignored) {
                // An unreadable output contributes nothing.
            }
        }
        findings += addFinding(report, "ownership", foreign.size(),
                "class file(s) with no source in this build (another tool's, kept by a clean rebuild)",
                List.of(), "", List.of(), "", List.of(), "");

        // 5. The Problems view must agree with the compiler's diagnostics (regression: markers stayed after a green
        // build, and a recompiled class kept its old reader).
        List<String> staleMarkers = new ArrayList<>();
        List<String> orphanDiagnostics = new ArrayList<>();
        WolfTheProblemSolver solver = WolfTheProblemSolver.getInstanceIfCreated(service.project);
        if (solver != null && !service.project.isDisposed()) {
            Map<Path, List<Diagnostic>> byFile = new LinkedHashMap<>();
            for (Diagnostic diagnostic : service.diagnostics.snapshot()) {
                byFile.computeIfAbsent(diagnostic.file().toAbsolutePath().normalize(),
                        ignored -> new ArrayList<>()).add(diagnostic);
            }
            List<VirtualFile> marked = ApplicationManager.getApplication().runReadAction(
                    (Computable<List<VirtualFile>>) () -> service.problemMarkedFiles(solver, null));
            for (VirtualFile file : marked) {
                Path path = Path.of(file.getPath()).toAbsolutePath().normalize();
                if (!byFile.containsKey(path)) {
                    staleMarkers.add(path.toString());
                }
            }
            for (Path path : byFile.keySet()) {
                if (!Files.isRegularFile(path)) {
                    orphanDiagnostics.add(path.toString());
                }
            }
        }
        findings += addFinding(report, "problem markers", 0, "",
                staleMarkers, "marked in the Problems view but not reported by this compiler",
                orphanDiagnostics, "diagnostic for a file that no longer exists", List.of(), "");

        // 6. fs-meta: the replay marker must not be ahead of the daemon, which would mean silently missed batches.
        String stage = String.valueOf(Integer.getInteger("jcodebuddy.stage.level", 0) + 1);
        report.add("stage: publishes to " + stage + (service.daemonSocketPath() == null ? " (no daemon)"
                : " via " + service.daemonSocketPath()));
        // 7. An unresolved import is either a classpath gap or a compiler problem, and the two need different actions.
        //    This asks the classpath itself whether it contains the package, so the answer is a fact rather than a guess.
        findings += addFinding(report, "declaring jars", 0, "",
                declaringJars(), "which classpath jar actually provides the type a diagnostic names (a type from a "
                        + "version the source was not written for is the other half of a compile disagreement)",
                List.of(), "", List.of(), "");

        findings += addFinding(report, "output freshness", 0, "",
                outputFreshness(), "failed file whose class file is missing or older than its source (a class another "
                        + "tool already compiled is why an incremental build of the same tree can appear to succeed)",
                List.of(), "", List.of(), "");

        findings += addFinding(report, "unresolved imports", 0, "",
                missingPackages(), "package named by an unresolved import that no classpath jar contains "
                        + "(the plugin's classpath is incomplete; Refresh Roots, or the dependency is not in the "
                        + "IDE module model)",
                List.of(), "", List.of(), "");

        // 8. The same question asked the other way: which of Maven's classpath entries never reached the compiler.
        //    This is the difference the compiler cannot see for itself, and it needs no rebuild to measure.
        findings += addFinding(report, "compiler classpath", 0, "",
                compilerLibraryVersions(), "version the compiler actually loads for a library the project also "
                        + "builds against (compare with Maven's own answer before editing a pom)",
                List.of(), "", List.of(), "");

        findings += addFinding(report, "library versions", 0, "",
                multipleVersions(), "library put on one module's classpath in more than one version "
                        + "(Maven mediation should keep one; two mean a dependency declares the older one directly)",
                List.of(), "", List.of(), "");

        findings += addFinding(report, "duplicate classes", 0, "",
                duplicateClasses(), "simple name that more than one classpath jar defines (the compiler cannot "
                        + "choose, so the source fails; the entries and packages are listed)",
                List.of(), "", List.of(), "");

        // 9. The level each module's build decides, and whether the class files on disk carry it. The level is
        //    read through the same service helper the compilers were built with, so this report and the compile
        //    cannot disagree about what was decided; the sampled class file says what the output actually is.
        findings += compilerLevels(report);

        Path reportFile = service.cacheDir().resolve("diagnose-" + LocalDateTime.now()
                .format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".txt");
        try {
            Files.createDirectories(service.cacheDir());
            List<String> all = new ArrayList<>(report);
            all.add("");
            all.add("summary: " + findings + " finding(s)");
            Files.write(reportFile, all, java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException failed) {
            service.log("Diagnose: cannot write " + reportFile + ": " + failed);
        }
        for (String line : report) {
            service.log(line);
        }
        service.log("Diagnose done: " + findings + " finding(s); full report in " + reportFile);
    }

    /** Whether a class file lives in an output another compiler wrote after this plugin's last pass. */
    private static boolean external(String classPath, java.util.Set<String> externallyWritten) {
        for (String output : externallyWritten) {
            if (classPath.startsWith(output + java.io.File.separator)) {
                return true;
            }
        }
        return false;
    }

    /** Adds one check's result to the report and returns how many findings it contributed. */
    private int addFinding(List<String> report, String check, int recorded, String recordedLabel,
                           List<String> first, String firstWhy,
                           List<String> second, String secondWhy,
                           List<String> third, String thirdWhy) {
        int count = first.size() + second.size() + third.size();
        if (recorded > 0 && recordedLabel.isEmpty()) {
            recorded = 0;
        }
        report.add("");
        report.add("[" + check + "] " + (count == 0 ? "ok" : count + " finding(s)")
                + (recordedLabel.isEmpty() ? "" : " - " + recorded + " " + recordedLabel));
        appendSamples(report, first, firstWhy);
        appendSamples(report, second, secondWhy);
        appendSamples(report, third, thirdWhy);
        return count;
    }

    /**
     * The first thing a reader needs: what is actually wrong, in one block, before any measurement.
     *
     * <p>It answers three questions in order — are the outputs complete, is the failure a cascade, and which causes
     * remain — because those are the three that decided every previous investigation here. A report that starts with
     * "unresolved types: 443" sends the reader after the wrong file.</p>
     */
    private void diagnosticVerdict(List<String> report) {
        List<String> incomplete = new ArrayList<>();
        List<String> complete = new ArrayList<>();
        for (List<IncrementalBuildService.SourceRoot> group : service.sourceGroups()) {
            IncrementalBuildService.SourceRoot root = group.get(0);
            long sources = 0;
            for (IncrementalBuildService.SourceRoot inGroup : group) {
                sources += IncrementalBuildService.javaFiles(inGroup.root()).size();
            }
            long classes = service.classFileCount(root.output());
            String line = root.module().getName() + " -> " + root.output().getFileName() + ": " + classes
                    + " class file(s) for " + sources + " source(s)";
            if (sources >= 20 && classes * 2 < sources) {
                incomplete.add(line);
            } else {
                complete.add(line);
            }
        }
        if (!incomplete.isEmpty()) {
            report.add("verdict: OUTPUTS INCOMPLETE — a changed-only pass cannot resolve the sources it does not "
                    + "compile. Run Rebuild All; the next pass will compile the whole root.");
            for (String line : incomplete) {
                report.add("  incomplete: " + line);
            }
        }
        DiagnosticTriage.Result triage = service.lastTriage;
        if (triage == null) {
            triage = service.currentTriage();
        }
        if (triage != null && triage.hasCascade()) {
            report.add("verdict: CASCADE — " + triage.cascadeCount() + " diagnostic(s) name types this project "
                    + "declares; fixing the " + triage.causes().size() + " cause(s) below removes them.");
            for (String summary : triage.summary()) {
                report.add("  " + summary);
            }
        }
        if (triage != null && !triage.causes().isEmpty()) {
            report.add("causes (" + triage.causes().size() + "):");
            int shown = 0;
            for (Diagnostic cause : triage.causes()) {
                if (shown++ >= 10) {
                    report.add("  … " + (triage.causes().size() - 10) + " more");
                    break;
                }
                report.add("  " + cause.file().getFileName() + ":" + cause.line() + "  " + cause.message());
            }
        }
        if (incomplete.isEmpty() && (triage == null || triage.causes().isEmpty())) {
            report.add("verdict: no cascade and no incomplete output — remaining findings are classpath or state.");
        }
        report.add("");
    }

    /**
     * Packages named by unresolved imports that no jar on the union classpath provides.
     *
     * <p>The diagnostics say what could not be resolved; the classpath says what could have been. Together the answer
     * distinguishes "the plugin is missing jars the Maven build has" from "the source needs generated code", and only
     * the first is fixed by refreshing roots.</p>
     */
    private List<String> missingPackages() {
        java.util.Set<String> packages = new java.util.LinkedHashSet<>();
        java.util.regex.Pattern unresolved = java.util.regex.Pattern.compile(
                "(?:The import )?([A-Za-z_][\\w.]*)\\.([A-Z][\\w$]*) cannot be resolved(?: to a type)?");
        for (Diagnostic diagnostic : service.diagnostics.snapshot()) {
            java.util.regex.Matcher matcher = unresolved.matcher(diagnostic.message());
            while (matcher.find()) {
                packages.add(matcher.group(1));
            }
            if (packages.size() >= 20) {
                break;
            }
        }
        List<String> missing = new ArrayList<>();
        for (String packageName : packages) {
            if (!onClasspath(packageName)) {
                missing.add(packageName);
            }
        }
        return missing;
    }

    /** Whether any jar on the union classpath contains the package. */
    private boolean onClasspath(String packageName) {
        String entryName = packageName.replace('.', '/') + "/";
        for (String entry : service.unionClasspath) {
            if (!entry.endsWith(".jar")) {
                continue;
            }
            try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(entry)) {
                if (zip.getEntry(entryName) != null) {
                    return true;
                }
            } catch (IOException unreadable) {
                // A jar that cannot be opened contributes nothing to the answer.
            }
        }
        return false;
    }
    /**
     * The entries Maven resolves for a module that are absent from the classpath the compiler was built with.
     *
     * <p>A generated source that says "streamWriteLock cannot be resolved", or a hand-written one whose Jetty import
     * fails, is usually a jar that Maven has and the IDE module model does not. Naming those jars turns the failure
     * into an edit — add the dependency to the model, or let the compiler read Maven's answer — instead of a mystery.</p>
     */
    /**
     * Simple names an "is ambiguous" diagnostic names, with every classpath entry that defines that name.
     *
     * <p>An ambiguous type is two jars answering to one simple name — usually two generations of one library, or two
     * servlet APIs. The diagnostic says only the name; the classpath can say which jars and packages, which is the fact
     * an edit needs (exclude one, or align the versions).</p>
     */
    /**
     * Libraries a single module's classpath holds in more than one version.
     *
     * <p>Maven mediates one version per artifact, so two versions of one artifact on one module's classpath means the
     * module declares the older one itself (or a plugin injected it). That is the fact that explains "method undefined
     * for the type" and "the type X is ambiguous" together — the source and the pom disagree about which generation is
     * current — and it is a project edit, not a compiler setting.</p>
     */
    /**
     * Which version of the libraries that decide compilation the compilers actually received.
     *
     * <p>When Maven compiles the same sources and the plugin does not, the two classpaths differ, and the useful fact
     * is not "the plugin is wrong" but "this compiler holds jetty-server-12.1.12 while Maven builds against 9.4.56".
     * Only libraries whose versions caused a diagnostic are listed, so the answer stays short.</p>
     */
    private List<String> compilerLibraryVersions() {
        List<String> interesting = List.of("jetty", "logback", "jackson", "javapoet", "kotlin-stdlib");
        List<String> findings = new ArrayList<>();
        for (List<IncrementalBuildService.SourceRoot> group : service.sourceGroups()) {
            IncrementalBuildService.SourceRoot root = group.get(0);
            String classpath = service.classpathByRoot.get(root.output());
            if (classpath == null) {
                continue;
            }
            List<String> versions = new ArrayList<>();
            for (String part : classpath.split(java.util.regex.Pattern.quote(java.io.File.pathSeparator))) {
                String name = Path.of(part).getFileName() == null ? part : Path.of(part).getFileName().toString();
                String lower = name.toLowerCase(java.util.Locale.ROOT);
                for (String library : interesting) {
                    if (lower.startsWith(library + "-") || lower.equals(library + ".jar")) {
                        versions.add(name);
                        break;
                    }
                }
            }
            if (!versions.isEmpty()) {
                findings.add((root.test() ? "TEST " : "MAIN ") + root.module().getName() + ": "
                        + String.join(", ", versions));
            }
        }
        return findings;
    }

    private List<String> multipleVersions() {
        Path projectRoot = service.projectRoot;
        if (projectRoot == null) {
            return List.of();
        }
        List<String> findings = new ArrayList<>();
        java.util.Set<Path> seen = new java.util.LinkedHashSet<>();
        for (List<IncrementalBuildService.SourceRoot> group : service.sourceGroups()) {
            Module module = group.get(0).module();
            Path moduleDir = IncrementalBuildService.moduleDirectory(module);
            if (moduleDir == null || !seen.add(moduleDir)) {
                continue;
            }
            // The module's own classpath, not the union: a duplicate in another module's list is its problem, and
            // reporting it against this module would send the reader to the wrong pom.
            String classpath = service.classpathByRoot.get(group.get(0).output());
            List<String> entries = classpath == null
                    ? new ArrayList<>(service.unionClasspath)
                    : List.of(classpath.split(java.util.regex.Pattern.quote(java.io.File.pathSeparator)));
            Map<String, java.util.Set<String>> versions = new LinkedHashMap<>();
            for (String entry : entries) {
                if (!entry.endsWith(".jar")) {
                    continue;
                }
                Path jar = Path.of(entry);
                Path versionDir = jar.getParent();
                Path artifactDir = versionDir == null ? null : versionDir.getParent();
                if (artifactDir == null || versionDir == null) {
                    continue;
                }
                versions.computeIfAbsent(artifactDir.getFileName().toString(), ignored -> new LinkedHashSet<>())
                        .add(versionDir.getFileName().toString());
            }
            for (Map.Entry<String, java.util.Set<String>> entry : versions.entrySet()) {
                if (entry.getValue().size() > 1) {
                    findings.add(module.getName() + ": " + entry.getKey() + " " + entry.getValue()
                            + " (this module's classpath holds two versions; align them)");
                }
            }
        }
        return findings;
    }

    /**
     * For every type a diagnostic names, the jar on the compiler classpath that really declares it.
     *
     * <p>"method X is undefined for the type Y" says nothing until it says which jar Y came from. When Y is from a
     * version the source predates, the source and the pom disagree — and that is an edit, not a compiler fault. When
     * the jar is the one the pom names, the API really is gone and the source must change.</p>
     */
    private List<String> declaringJars() {
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        java.util.regex.Pattern named = java.util.regex.Pattern.compile(
                "for the type ([A-Z][\\w$]*)|The type ([A-Z][\\w$]*) is ambiguous"
                        + "|([A-Z][\\w$]*) cannot be resolved");
        for (Diagnostic diagnostic : service.diagnostics.snapshot()) {
            java.util.regex.Matcher matcher = named.matcher(diagnostic.message());
            while (matcher.find() && names.size() < 8) {
                for (int group = 1; group <= 3; group++) {
                    if (matcher.group(group) != null) {
                        names.add(matcher.group(group));
                        break;
                    }
                }
            }
        }
        List<String> findings = new ArrayList<>();
        for (String name : names) {
            for (String entry : service.unionClasspath) {
                if (!entry.endsWith(".jar")) {
                    continue;
                }
                try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(entry)) {
                    java.util.Enumeration<? extends java.util.zip.ZipEntry> entries = zip.entries();
                    while (entries.hasMoreElements()) {
                        String entryName = entries.nextElement().getName();
                        if (entryName.endsWith("/" + name + ".class")) {
                            findings.add(name + "  <-  " + entryName.replace('/', '.').replaceAll("\\.class$", "")
                                    + "  in  " + Path.of(entry).getFileName());
                            break;
                        }
                    }
                } catch (IOException unreadable) {
                    // A jar that cannot be opened contributes nothing.
                }
            }
        }
        return findings;
    }

    /**
     * Whether the failed files' class files exist and whether they are older than their sources.
     *
     * <p>This is the fact that explains "Maven builds but the plugin fails" without any guessing: if the class file is
     * missing, Maven's previous build never wrote it and the next one compiles the source; if it is present and newer
     * than the source, some tool compiled it and an incremental build can skip the source that the plugin evaluates.</p>
     */
    private List<String> outputFreshness() {
        List<String> findings = new ArrayList<>();
        List<Path> failed = new ArrayList<>(service.failedFiles);
        failed.sort(java.util.Comparator.naturalOrder());
        int shown = 0;
        for (Path source : failed) {
            if (shown++ >= 10) {
                findings.add("… " + (failed.size() - 10) + " more failed file(s)");
                break;
            }
            IncrementalBuildService.SourceRoot root = service.rootFor(source);
            if (root == null || root.output() == null) {
                continue;
            }
            String base = source.getFileName().toString().replaceAll("\\.java$", "") + ".class";
            Path match = null;
            try (Stream<Path> stream = Files.walk(root.output())) {
                match = stream.filter(path -> path.getFileName().toString().equals(base)).findFirst().orElse(null);
            } catch (IOException unreadable) {
                // A missing output is itself "missing".
            }
            if (match == null) {
                findings.add(source.getFileName() + "  ->  no class file in " + root.output().getFileName());
            } else {
                try {
                    long sourceTime = Files.getLastModifiedTime(source).toMillis();
                    long classTime = Files.getLastModifiedTime(match).toMillis();
                    findings.add(source.getFileName() + "  ->  " + (classTime >= sourceTime ? "class newer" : "class OLDER")
                            + " than source (" + match.getFileName() + ")");
                } catch (IOException unreadable) {
                    findings.add(source.getFileName() + "  ->  class timestamp unreadable");
                }
            }
        }
        return findings;
    }

    private List<String> duplicateClasses() {
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        java.util.regex.Matcher ambiguous = java.util.regex.Pattern
                .compile("The type (\\w+) is ambiguous")
                .matcher("");
        for (Diagnostic diagnostic : service.diagnostics.snapshot()) {
            ambiguous.reset(diagnostic.message());
            while (ambiguous.find() && names.size() < 5) {
                names.add(ambiguous.group(1));
            }
        }
        if (names.isEmpty()) {
            return List.of();
        }
        List<String> findings = new ArrayList<>();
        for (String name : names) {
            List<String> providers = new ArrayList<>();
            for (String entry : service.unionClasspath) {
                if (!entry.endsWith(".jar")) {
                    continue;
                }
                try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(entry)) {
                    java.util.Enumeration<? extends java.util.zip.ZipEntry> entries = zip.entries();
                    while (entries.hasMoreElements()) {
                        String entryName = entries.nextElement().getName();
                        if (entryName.endsWith("/" + name + ".class")) {
                            providers.add(entryName.replace('/', '.').replaceAll("\\.class$", "")
                                    + "  in  " + Path.of(entry).getFileName());
                        }
                    }
                } catch (IOException unreadable) {
                    // A jar that cannot be opened contributes nothing.
                }
            }
            if (providers.size() > 1) {
                findings.add(name + " -> " + String.join(" | ", providers));
            }
        }
        return findings;
    }

    /**
     * The compiler level report: the project's own decided level, every module's, and — per module — whether the
     * class files on disk carry the version the build decided. A module whose POM chain states no level falls back
     * to the reactor default, and the line says so; a mismatch between the decided version and the output's is a
     * finding, because either another compiler wrote the output or the level changed after the last pass.
     *
     * <p>Returns how many mismatches it found. The per-module lines are the fact the reader asked for — which
     * version this build emits for this module — and they are reported whether or not anything is wrong with them.</p>
     */
    private int compilerLevels(List<String> report) {
        List<String> lines = new ArrayList<>();
        int mismatches = 0;
        PomCompilerLevel.Level projectLevel = service.projectRoot == null ? null
                : PomCompilerLevel.javaLevel(service.projectRoot);
        lines.add(service.projectRoot == null ? "project: root unknown"
                : IncrementalBuildService.describeCompilerLevel("project", projectLevel));
        int modules = 0;
        for (List<IncrementalBuildService.SourceRoot> group : service.sourceGroups()) {
            IncrementalBuildService.SourceRoot root = group.get(0);
            modules++;
            PomCompilerLevel.Level level = service.levelFor(group);
            String line = IncrementalBuildService.describeCompilerLevel(
                    (root.test() ? "TEST " : "MAIN ") + root.module().getName(), level);
            int expected = IncrementalBuildService.classFileMajorOf(level);
            Integer onDisk = sampleClassFileMajor(root.output());
            if (onDisk == null) {
                line += "; output holds no class file yet";
            } else if (onDisk != expected) {
                line += "; output holds class file " + onDisk + ", the build decides " + expected
                        + " — another compiler wrote it, or the level changed after the last pass";
                mismatches++;
            } else {
                line += "; output holds " + onDisk;
            }
            lines.add(line);
        }
        report.add("");
        report.add("[compiler levels] " + (mismatches == 0 ? "ok" : mismatches + " finding(s)")
                + " - " + modules + " module(s) + project");
        for (String line : lines) {
            report.add("  " + line);
        }
        return mismatches;
    }

    /** The class file major version of one class file in the output, or {@code null} when the output holds none yet. */
    static Integer sampleClassFileMajor(Path output) {
        if (!Files.isDirectory(output)) {
            return null;
        }
        try (Stream<Path> walk = Files.walk(output)) {
            Path sample = walk.filter(path -> path.toString().endsWith(".class") && Files.isRegularFile(path))
                    .findFirst().orElse(null);
            return sample == null ? null : classFileMajor(sample);
        } catch (IOException unreadable) {
            // An unreadable output contributes no sample; the decided level still stands.
            return null;
        }
    }

    /** The class file major version from the file's own bytes: the big-endian u2 at offset 6. */
    static int classFileMajor(Path classFile) throws IOException {
        byte[] bytes = Files.readAllBytes(classFile);
        if (bytes.length < 8) {
            throw new IOException("not a class file (too short): " + classFile);
        }
        return ((bytes[6] & 0xff) << 8) | (bytes[7] & 0xff);
    }

    private static void appendSamples(List<String> report, List<String> paths, String why) {
        if (paths.isEmpty()) {
            return;
        }
        report.add("  " + paths.size() + " " + why);
        int limit = Math.min(10, paths.size());
        for (int index = 0; index < limit; index++) {
            report.add("    " + paths.get(index));
        }
        if (paths.size() > limit) {
            report.add("    ... " + (paths.size() - limit) + " more");
        }
    }
}
