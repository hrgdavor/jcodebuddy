package hr.hrg.jetbrains.jcodebuddy.incremental;

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileFilter;
import com.intellij.problems.WolfTheProblemSolver;
import hr.hrg.jcodebuddy.compile.EcjIncrementalCompiler;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Publishes one compile pass to every surface the IDE shows it on: the in-memory diagnostic store
 * (the external annotator reads it), the Problems view and the Project view's problem marks, the
 * build log, and the failed-file bookkeeping that guarantees every failure stays visible.
 *
 * <p>Extracted from {@link IncrementalBuildService}, which keeps the compile loop and the state
 * (diagnostics store, failed files, last-pass file list) and calls in here at the points where a
 * pass ends. The service's same-named methods are thin delegates, so the call sites in the loop
 * did not move; the publishing rules live in one place.</p>
 */
final class DiagnosticsPublisher {

    private static final Pattern DIAGNOSTIC = Pattern.compile("^(.+):(\\d+)\\s{2}(.*)$");

    /**
     * How many per-diagnostic lines a failed pass prints. The detail is for the fixer, the bound is for
     * the log: a broken classpath measured 55,967 diagnostics, and every line used to be one log line —
     * one file append each — on the thread that ran the pass.
     */
    private static final int MAX_LOGGED_DIAGNOSTICS = 50;

    private final IncrementalBuildService service;

    /**
     * The Project-view marks this publisher owns, maintained instead of scanned every pass (latency plan,
     * Phase 1 item 3 — the part T5 deferred); see its class.
     */
    private final WolfMarkTracker wolfMarks = new WolfMarkTracker();

    /**
     * The single thread that applies mark and clear operations to {@link WolfTheProblemSolver}, in
     * request order. The tracker moves when a request is made and the solver when the queued task runs;
     * one thread keeps the two in step — a delayed clear can never run after a later report that
     * re-marked the same file. The thread is a daemon and exists only while a pass asks for work.
     */
    private volatile ExecutorService wolfThread;
    private volatile boolean wolfThreadShutdown;

    DiagnosticsPublisher(IncrementalBuildService service) {
        this.service = service;
    }

    /** Stops the wolf thread; best-effort, called from the service's dispose. */
    void shutdown() {
        wolfThreadShutdown = true;
        ExecutorService current = wolfThread;
        if (current != null) {
            current.shutdownNow();
        }
    }

    /** Queues one mark/clear task; after a shutdown the work is dropped — the project is going away. */
    private void submitWolfWork(Runnable task) {
        ExecutorService executor = wolfExecutor();
        if (executor != null) {
            executor.submit(task);
        }
    }

    private ExecutorService wolfExecutor() {
        ExecutorService current = wolfThread;
        if (current == null) {
            synchronized (this) {
                if (wolfThread == null && !wolfThreadShutdown) {
                    wolfThread = Executors.newSingleThreadExecutor(runnable -> {
                        Thread thread = new Thread(runnable, "jcodebuddy-wolf");
                        thread.setDaemon(true);
                        return thread;
                    });
                }
                current = wolfThread;
            }
        }
        return current;
    }

    /**
     * The compiler's problems as diagnostics, positions included.
     *
     * <p>No text is parsed: ECJ reports a file, a line, a message and a severity for every problem it finds, and that
     * is what the annotator, the Problems view and List Failed all read.</p>
     */
    static List<Diagnostic> toDiagnostics(List<hr.hrg.jcodebuddy.compile.CompileProblem> problems,
                                          Path fallbackRoot) {
        List<Diagnostic> converted = new ArrayList<>(problems.size());
        for (hr.hrg.jcodebuddy.compile.CompileProblem problem : problems) {
            if (!problem.error()) {
                continue;
            }
            Path file = problem.file();
            if (!Files.isRegularFile(file)) {
                file = fallbackRoot;
            }
            converted.add(new Diagnostic(file, problem.line(), problem.column(), problem.message()));
        }
        return converted;
    }

    void publishGroup(List<IncrementalBuildService.SourceRoot> group, EcjIncrementalCompiler compiler) {
        List<Diagnostic> parsed = compiler.lastProblems().isEmpty()
                ? List.of()
                : toDiagnostics(compiler.lastProblems(), group.get(0).root());
        int total = parsed.size();
        // A broken classpath can produce tens of thousands of diagnostics (measured: 55,967). Storing all of them
        // costs memory and a large save while the compiler is still working; the first thousand localise the
        // problem just as well. The count in the log stays the real total.
        if (total > 1000) {
            parsed = new ArrayList<>(parsed.subList(0, 1000));
        }
        for (IncrementalBuildService.SourceRoot root : group) {
            service.diagnostics.replaceRoot(root.root(), List.of());
        }
        service.diagnostics.replaceRoot(group.get(0).root(), parsed);
        service.saveDiagnostics();
        String modules = group.stream().map(root -> root.module().getName()).distinct()
                .collect(java.util.stream.Collectors.joining(", "));
        int warnings = (int) compiler.lastProblems().stream().filter(problem -> !problem.error()).count();
        if (parsed.isEmpty()) {
            service.log("Compile OK [" + modules + "] " + group.get(0).root()
                    + (warnings == 0 ? "" : " (" + warnings + " warning(s))"));
        } else {
            service.log("Compile FAILED [" + modules + "] " + total
                    + " diagnostic(s)" + (warnings == 0 ? "" : ", " + warnings + " warning(s)")
                    + "; first: " + parsed.getFirst().message());
        }
    }

    void publish(IncrementalBuildService.SourceRoot root, EcjIncrementalCompiler compiler) {
        List<Diagnostic> structuredDiagnostics = toDiagnostics(compiler.lastProblems(), root.root());
        if (!structuredDiagnostics.isEmpty() || compiler.lastProblems().isEmpty()) {
            // A file that failed keeps its own errors; every other file that merely *uses* a type from it gets a
            // follow-on diagnostic ("refers to the missing type", "cannot be resolved"). Those are consequences, not
            // independent mistakes: the declaring file is the one to edit. Publishing them puts the same root cause
            // under hundreds of squiggles, which is what makes a broken generated class look like a project-wide
            // failure. Suppress only when the declaring file is itself failing — a genuinely deleted type has no
            // declaring file in the project, so that case still reports in every user.
            int suppressed = 0;
            if (!structuredDiagnostics.isEmpty()) {
                Map<String, Path> types = service.projectTypes();
                List<Diagnostic> independent = new ArrayList<>();
                Set<Path> consequences = new LinkedHashSet<>();
                for (Diagnostic diagnostic : structuredDiagnostics) {
                    Path declaredIn = DiagnosticTriage.declaringFile(diagnostic.message(), types);
                    Path reporting = diagnostic.file().toAbsolutePath().normalize();
                    boolean consequence = declaredIn != null && !declaredIn.equals(reporting)
                            && (service.failedFiles.contains(declaredIn)
                                    || !service.diagnostics.forFile(declaredIn.toString()).isEmpty());
                    if (consequence) {
                        suppressed++;
                        consequences.add(reporting);
                        continue;
                    }
                    independent.add(diagnostic);
                }
                if (suppressed > 0) {
                    // A file whose only diagnostics were consequences did compile against a broken class; leaving it in
                    // the failed set would produce a generic fallback diagnostic for it in ensureDiagnosticsForFailures.
                    for (Path file : consequences) {
                        if (independent.stream().noneMatch(
                                diagnostic -> diagnostic.file().toAbsolutePath().normalize().equals(file))) {
                            service.failedFiles.remove(file);
                        }
                    }
                    structuredDiagnostics = independent;
                }
            }
            service.diagnostics.replaceRoot(root.root(), structuredDiagnostics);
            service.saveDiagnostics();
            int warnings = (int) compiler.lastProblems().stream().filter(problem -> !problem.error()).count();
            if (structuredDiagnostics.isEmpty()) {
                if (suppressed == 0) {
                    service.logQuiet("Compile OK [" + root.module().getName() + "] " + root.root()
                            + (warnings == 0 ? "" : " (" + warnings + " warning(s))"));
                } else {
                    service.logQuiet("Compile [" + root.module().getName() + "] " + suppressed + " cascade diagnostic(s) suppressed: "
                            + "the types they name are declared by files that failed in this pass");
                }
            } else {
                service.log("Compile FAILED [" + root.module().getName() + "] "
                        + structuredDiagnostics.size() + " diagnostic(s)"
                        + (suppressed == 0 ? "" : ", " + suppressed + " cascade suppressed")
                        + (warnings == 0 ? "" : ", " + warnings + " warning(s)")
                        + "; first: " + structuredDiagnostics.getFirst().message());
                logDiagnosticLines(structuredDiagnostics);
            }
            return;
        }
        List<Diagnostic> parsed = new ArrayList<>();
        for (String error : compiler.lastErrors()) {
            Matcher matcher = DIAGNOSTIC.matcher(error);
            if (matcher.matches()) {
                parsed.add(new Diagnostic(
                        Path.of(matcher.group(1)).toAbsolutePath().normalize(),
                        Integer.parseInt(matcher.group(2)),
                        0,
                        matcher.group(3)));
            } else {
                // A rendered compiler message that names no file stays on the root; structured problems never arrive
                // here, so this is the only remaining case.
                parsed.add(new Diagnostic(root.root(), 0, 0, error));
            }
        }
        service.diagnostics.replaceRoot(root.root(), parsed);
        service.saveDiagnostics();
        if (parsed.isEmpty()) {
            service.logQuiet("Compile OK [" + root.module().getName() + "] " + root.root());
        } else {
            service.log("Compile FAILED [" + root.module().getName() + "] " + parsed.size()
                    + " diagnostic(s); first: " + parsed.getFirst().message());
            logDiagnosticLines(parsed);
        }
    }

    /**
     * The per-diagnostic lines a failed pass prints — the detail only failures get (latency plan,
     * Phase 1 item 5) — at most {@link #MAX_LOGGED_DIAGNOSTICS} of them, then the count that is left.
     */
    private void logDiagnosticLines(List<Diagnostic> diagnostics) {
        int shown = Math.min(diagnostics.size(), MAX_LOGGED_DIAGNOSTICS);
        for (int index = 0; index < shown; index++) {
            Diagnostic diagnostic = diagnostics.get(index);
            service.log("  " + diagnostic.file() + ":" + diagnostic.line() + ":" + diagnostic.column()
                    + "  " + diagnostic.message());
        }
        if (diagnostics.size() > shown) {
            service.log("  ... " + (diagnostics.size() - shown) + " more diagnostic(s); see the Errors tab");
        }
    }
    /**
     * The files a failed compile blames, each guaranteed a diagnostic.
     *
     * <p>Both ECJ formats are read. A failure whose message names no file keeps the compiled set as the fallback, and
     * every file in it receives the best message available, because a file recorded as failed with no diagnostic is
     * invisible in the Problems view and a placeholder in List Failed.</p>
     */
    Set<Path> errorFiles(EcjIncrementalCompiler compiler, Set<Path> fallback, Path sourceRoot) {
        List<String> errors = compiler.lastErrors();
        Set<Path> files = new LinkedHashSet<>();
        for (Diagnostic diagnostic : toDiagnostics(compiler.lastProblems(), sourceRoot)) {
            Path file = diagnostic.file();
            if (Files.isRegularFile(file)) {
                files.add(file);
            }
        }
        if (files.isEmpty()) {
            files.addAll(fallback);
        }
        List<Diagnostic> missing = new ArrayList<>();
        for (Path file : files) {
            if (!service.diagnostics.forFile(file.toString()).isEmpty()) {
                continue;
            }
            missing.add(new Diagnostic(file, 0, 0, messageFor(file, errors, sourceRoot)));
        }
        if (!missing.isEmpty()) {
            service.diagnostics.addDiagnostics(missing);
        }
        return files;
    }

    /** The message for a file no diagnostic named: the first error that mentions it, else the first error. */
    private static String messageFor(Path file, List<String> errors, Path sourceRoot) {
        String name = file.getFileName() == null ? file.toString() : file.getFileName().toString();
        for (String error : errors) {
            if (error.contains(name)) {
                return error.trim();
            }
        }
        for (String error : errors) {
            String trimmed = error.trim();
            if (!trimmed.isEmpty()) {
                return trimmed;
            }
        }
        return "compile failed (no message reported)";
    }

    /**
     * Gives every failed file a diagnostic if the compiler's problems did not name it.
     *
     * <p>A unit can fail because of another unit (a generated class that calls a method the hand-written type lacks),
     * and ECJ then reports the problem against the file it read. The failed file still has to be visible, so it gets the
     * best message available: a problem that mentions it, else the first problem of the pass.</p>
     */
    void ensureDiagnosticsForFailures() {
        if (service.failedFiles.isEmpty()) {
            return;
        }
        String fallbackMessage = null;
        for (List<Diagnostic> diagnosticsForFile : snapshotDiagnosticsByFile().values()) {
            for (Diagnostic diagnostic : diagnosticsForFile) {
                if (fallbackMessage == null && !diagnostic.message().isBlank()) {
                    fallbackMessage = diagnostic.message();
                }
            }
        }
        if (fallbackMessage == null && !service.lastCompileErrors.isEmpty()) {
            // A file ECJ never parsed (a path it refused before the batch) leaves no IProblem at all; its raw message
            // is the only explanation, and without it the Problems view shows a generic entry.
            fallbackMessage = service.lastCompileErrors.get(0);
        }
        List<Diagnostic> added = new ArrayList<>();
        for (Path failed : service.failedFiles) {
            if (!service.diagnostics.forFile(failed.toString()).isEmpty()) {
                continue;
            }
            String message = failureMessage(failed);
            if (message == null) {
                message = fallbackMessage == null ? "compile failed" : fallbackMessage;
            }
            added.add(new Diagnostic(failed, 0, 0, message));
        }
        if (!added.isEmpty()) {
            service.diagnostics.addDiagnostics(added);
            service.saveDiagnostics();
        }
    }

    /** A diagnostic message that names this file, from the persisted set, or {@code null}. */
    private String failureMessage(Path file) {
        String name = file.getFileName() == null ? file.toString() : file.getFileName().toString();
        for (List<Diagnostic> diagnosticsForFile : snapshotDiagnosticsByFile().values()) {
            for (Diagnostic diagnostic : diagnosticsForFile) {
                if (diagnostic.message().contains(name)) {
                    return diagnostic.message();
                }
            }
        }
        return null;
    }

    Map<Path, List<Diagnostic>> snapshotDiagnosticsByFile() {
        Map<Path, List<Diagnostic>> byFile = new LinkedHashMap<>();
        for (Diagnostic diagnostic : service.diagnostics.snapshot()) {
            byFile.computeIfAbsent(diagnostic.file().toAbsolutePath().normalize(),
                    ignored -> new ArrayList<>()).add(diagnostic);
        }
        return byFile;
    }

    /**
     * The diagnostics currently held, for the tool window's Errors tab. The platform's Project Errors panel is not
     * writable by third-party plugins on 2026.3 (its collector is an internal module), so the plugin shows the same
     * entries where it can: here, in the editor and in the Project view.
     */
    List<Diagnostic> currentDiagnostics() {
        List<Diagnostic> all = new ArrayList<>(service.diagnostics.snapshot());
        all.sort(java.util.Comparator.comparing((Diagnostic diagnostic) -> diagnostic.file().toString())
                .thenComparingInt(Diagnostic::line)
                .thenComparingInt(Diagnostic::column));
        return all;
    }

    /**
     * A cheap fingerprint of the diagnostics currently held, so a viewer can notice a change without polling the
     * sorted list. The Errors tab compares this every half second; it reloads only when a pass actually changed
     * something, and needs no log line as its trigger (startup restore, suppression and annotation updates all
     * change the store without a compile line being the last thing logged).
     */
    long diagnosticsRevision() {
        long revision = 17;
        for (Diagnostic diagnostic : service.diagnostics.snapshot()) {
            revision = revision * 31 + diagnostic.file().hashCode();
            revision = revision * 31 + diagnostic.line();
            revision = revision * 31 + diagnostic.column();
            revision = revision * 31 + diagnostic.message().hashCode();
        }
        return revision;
    }

    /**
     * Publishes the compiler's diagnostics to IntelliJ's Problems view.
     *
     * <p>The Project view's red underlines and the Problems view read {@code WolfTheProblemSolver}; an editor's
     * squiggles come from the external annotator. Only clearing problems was implemented, so a compile failure was
     * visible in the log and in the editor but absent from the Problems view. Files that are clean are cleared, so the
     * two views cannot drift apart.</p>
     *
     * <p>The stale set — what the solver still marks but this compiler no longer reports — comes from the
     * maintained {@link WolfMarkTracker}, not from a per-pass scan of every marked file under the source
     * roots (latency plan, Phase 1 item 3). Once per session a scan seeds the tracker from whatever the
     * solver already holds, so marks another producer left behind are cleared like every pass used to
     * clear them.</p>
     */
    void reportProjectViewProblems() {
        WolfTheProblemSolver solver = WolfTheProblemSolver.getInstanceIfCreated(service.project);
        if (solver == null || service.project.isDisposed()) {
            return;
        }
        Map<Path, List<Diagnostic>> byFile = new LinkedHashMap<>();
        for (Diagnostic diagnostic : service.diagnostics.snapshot()) {
            Path path = diagnostic.file().toAbsolutePath().normalize();
            byFile.computeIfAbsent(path, ignored -> new ArrayList<>()).add(diagnostic);
        }
        // The platform's Project Errors tab can still hold javac errors from an earlier IDE build, even when this
        // compiler has just built the same files cleanly. Withdraw those entries for the files of the last pass.
        IdeProblemsCleaner.clearObsolete(service.project, List.copyOf(service.lastCompiledFiles), byFile.keySet(),
                service::log);
        if (!wolfMarks.seeded()) {
            seedWolfMarks(solver);
        }
        // Clear what the IDE still marks but this compiler no longer reports. Diagnostics only name problem files,
        // so the stale set cannot be derived from them — a repaired file carries no diagnostic. The maintained
        // tracker is the writer's side of the same fact: what was marked, minus what is reported now.
        List<Path> stale = wolfMarks.staleFor(byFile.keySet());
        if (byFile.isEmpty() && stale.isEmpty()) {
            service.problemsView.publish(Map.of());
            return;
        }
        // The tracker moves with the request, not with the queued task below: the next pass must see this
        // pass's marks even while that task is still queued, and the single wolf thread applies the tasks
        // in request order, so a delayed clear can never undo a later report.
        wolfMarks.reported(byFile.keySet());
        // A pooled thread, not the EDT: reportProblems and clearProblems both require a background thread, and the
        // write action goes inside it. Calling this from invokeLater threw "Access from EDT is not allowed" and left
        // the Problems view empty.
        submitWolfWork(() -> {
            if (service.project.isDisposed()) {
                return;
            }
            LocalFileSystem files = LocalFileSystem.getInstance();
            for (Path path : stale) {
                VirtualFile file = files.findFileByNioFile(path);
                if (file == null) {
                    continue;
                }
                com.intellij.openapi.application.WriteAction.run(() -> {
                    if (!service.project.isDisposed()) {
                        solver.clearProblems(file);
                    }
                });
            }
            for (Map.Entry<Path, List<Diagnostic>> entry : byFile.entrySet()) {
                // findFileByPath takes a system-independent path; Path.toString() on Windows is not one, and a null
                // result here silently skipped every file, which is why the Project view stayed clean after a failed
                // compile. The NIO lookup takes the Path exactly as the compiler stored it.
                VirtualFile file = files.findFileByNioFile(entry.getKey());
                if (file == null) {
                    continue;
                }
                List<com.intellij.problems.Problem> problems = new ArrayList<>();
                for (Diagnostic diagnostic : entry.getValue()) {
                    com.intellij.codeInsight.daemon.impl.HighlightInfo info = highlightInfo(file, diagnostic);
                    if (info != null) {
                        problems.add(new com.intellij.codeInsight.problems.ProblemImpl(file, info, true));
                    }
                }
                com.intellij.openapi.application.WriteAction.run(() -> {
                    if (!service.project.isDisposed()) {
                        return;
                    }
                    if (problems.isEmpty()) {
                        solver.clearProblems(file);
                    } else {
                        solver.reportProblems(file, problems);
                    }
                });
            }
            service.problemsView.publish(byFile);
        });
    }

    /**
     * The once-per-session scan that seeds {@link #wolfMarks} from what the solver already holds — the
     * marks another producer (an IDE build) left behind. It is the only walk of its kind left: every
     * later pass reads the maintained set instead.
     */
    private void seedWolfMarks(WolfTheProblemSolver solver) {
        List<VirtualFile> marked = ApplicationManager.getApplication().runReadAction(
                (Computable<List<VirtualFile>>) () -> problemMarkedFiles(solver, null));
        List<Path> paths = new ArrayList<>(marked.size());
        for (VirtualFile file : marked) {
            paths.add(Path.of(file.getPath()).toAbsolutePath().normalize());
        }
        wolfMarks.seed(paths);
    }

    /** The highlight a problem entry needs: the diagnostic's line, with the whole line as its range. */
    private com.intellij.codeInsight.daemon.impl.HighlightInfo highlightInfo(VirtualFile file,
                                                                             Diagnostic diagnostic) {
        try {
            String text = VfsUtilCore.loadText(file);
            int start = 0;
            for (int line = 1; line < Math.max(1, diagnostic.line()); line++) {
                int next = text.indexOf('\n', start);
                if (next < 0) {
                    break;
                }
                start = next + 1;
            }
            int end = text.indexOf('\n', start);
            if (end < 0) {
                end = text.length();
            }
            return com.intellij.codeInsight.daemon.impl.HighlightInfo
                    .newHighlightInfo(com.intellij.codeInsight.daemon.impl.HighlightInfoType.ERROR)
                    .range(start, Math.max(start, end))
                    .description(diagnostic.message())
                    .create();
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
    }

    /**
     * Clears the Project-view problem marks (the red wavy underlines under a file, package or module name) for
     * Java files this loop compiles.
     *
     * <p>Those marks are not editor highlighting: IntelliJ keeps them in {@link WolfTheProblemSolver}, the
     * Project view renders them, and they survive a successful compile, an editor restart of the daemon and
     * {@link #refreshHighlighting()} — which is why a build can be clean while the tree still looks broken.
     * They are normally written by the IDE's own build, which this plugin replaces, so nothing else clears
     * them. Only files under this plugin's source roots are touched: a problem reported for a file this loop
     * does not compile is left alone.</p>
     *
     * @param only files to check, or {@code null} to clear every marked Java file under the project's sources
     */
    void clearProjectViewProblems(Collection<Path> only) {
        WolfTheProblemSolver solver = WolfTheProblemSolver.getInstanceIfCreated(service.project);
        if (solver == null || service.project.isDisposed()) {
            return;
        }
        List<VirtualFile> marked = ApplicationManager.getApplication().runReadAction(
                (Computable<List<VirtualFile>>) () -> problemMarkedFiles(solver, only));
        List<VirtualFile> stale = new ArrayList<>();
        for (VirtualFile file : marked) {
            Path path = Path.of(file.getPath()).toAbsolutePath().normalize();
            if (service.diagnostics.forFile(path.toString()).isEmpty()) {
                stale.add(file);
            }
        }
        if (stale.isEmpty()) {
            return;
        }
        service.log("Clearing " + stale.size() + " stale Project-view problem marker(s)");
        List<Path> stalePaths = new ArrayList<>(stale.size());
        for (VirtualFile file : stale) {
            stalePaths.add(Path.of(file.getPath()).toAbsolutePath().normalize());
        }
        if (only == null) {
            // Every mark went, whoever wrote it: the maintained set starts from empty.
            wolfMarks.clearedAll();
        } else {
            wolfMarks.cleared(stalePaths);
        }
        // Background thread plus a write action, like reporting: clearProblems refuses the EDT as well.
        // The same single wolf thread as the reports, in request order: a delayed clear can never run
        // after a later report that re-marked the same file.
        submitWolfWork(() -> {
            if (service.project.isDisposed()) {
                return;
            }
            for (VirtualFile file : stale) {
                com.intellij.openapi.application.WriteAction.run(() -> {
                    if (!service.project.isDisposed()) {
                        solver.clearProblems(file);
                    }
                });
            }
        });
    }

    /** The read-action half of {@link #clearProjectViewProblems(Collection)}. */
    List<VirtualFile> problemMarkedFiles(WolfTheProblemSolver solver, Collection<Path> only) {
        List<VirtualFile> marked = new ArrayList<>();
        LocalFileSystem files = LocalFileSystem.getInstance();
        if (only != null) {
            for (Path path : only) {
                VirtualFile file = files.findFileByNioFile(path);
                if (file != null && solver.isProblemFile(file)) {
                    marked.add(file);
                }
            }
            return marked;
        }
        for (IncrementalBuildService.SourceRoot root : service.sourceRoots) {
            VirtualFile dir = files.findFileByNioFile(root.root());
            if (dir == null) {
                continue;
            }
            VfsUtilCore.iterateChildrenRecursively(dir, VirtualFileFilter.ALL, file -> {
                if (!file.isDirectory()
                        && file.getName().endsWith(".java")
                        && solver.isProblemFile(file)) {
                    marked.add(file);
                }
                return true;
            });
        }
        return marked;
    }

    void refreshHighlighting() {
        ApplicationManager.getApplication().invokeLater(
                () -> DaemonCodeAnalyzer.getInstance(service.project).restart());
    }
}
