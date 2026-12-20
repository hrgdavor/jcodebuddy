package hr.hrg.jetbrains.jcodebuddy.incremental;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * The POM-versus-model concern: detecting that the reactor's POM chain drifted from the classpath lock the
 * compilers were built from, and coordinating the one IDE Maven model reload the plugin ever performs.
 *
 * <p>Extracted from {@link IncrementalBuildService}. Two jobs, one reason — the imported model and the POMs
 * can disagree, and each job answers a different half of that:</p>
 *
 * <ul>
 *   <li><b>Drift detection</b> ({@link #pomsChanged()}): a dependency added to any POM in the multi-module tree
 *   changes one line of the companion, and the module classpaths must be re-derived before the next compile. The
 *   coordinator writes the marker that survives to the next Clean Rebuild; rebuilding the compilers is the
 *   service's decision, not this class's.</li>
 *   <li><b>The reload</b> ({@link #reloadAndWait(long)}): a deliberate, user-requested exception to the
 *   plugin's "never invoke Maven" rule (AGENTS.md § 2), confined to a clean rebuild whose POM/model check
 *   already found a disagreement. The IDE performs its normal import — the plugin only triggers the
 *   {@code Maven.Reimport} action and observes the resulting module model. Regular builds never take this
 *   path; the wait is bounded, and the clean rebuild continues regardless, reporting missing types if the
 *   model is still stale.</li>
 * </ul>
 */
final class MavenReloadCoordinator {

    private final IncrementalBuildService service;

    /**
     * Whether a pass owes the full chain check: the fs-meta stream delivers every pom.xml change under the
     * root, so the check runs when an event says the chain may have changed, not on every pass (latency plan,
     * Phase 1 item 4); see its class.
     */
    private final PomCheckGate pomCheckGate = new PomCheckGate();

    MavenReloadCoordinator(IncrementalBuildService service) {
        this.service = service;
    }

    /** Records one delivered pom.xml change or deletion; the next pass's drift check reads the chain for real. */
    void notePomEvent(Path pom) {
        pomCheckGate.note(pom);
    }

    /** The watch may have missed changes (an overflow batch): the next drift check runs in full. */
    void noteWatchGap() {
        pomCheckGate.noteGap();
    }

    // ---------------------------------------------------------------- the clean rebuild's pre-reload check

    /** Whether a clean rebuild should pay for a Maven reload: a POM drift marker, or unresolved types from the last pass. */
    boolean reloadNeeded() {
        return mavenReloadNeeded() || hasUnresolvedTypeDiagnostics();
    }

    /**
     * Asks the IDE's Maven integration to reload the imported model (the same action as "Reload All Maven
     * Projects") and waits until every listed module's classpath agrees with its POMs again; the marker is
     * consumed either way, because a reload that changes nothing must not be paid for twice.
     *
     * @return {@code true} when the imported model changed within the timeout
     */
    boolean reloadAndWait(long timeoutMillis) {
        boolean updated = reloadModel(timeoutMillis);
        clearMavenReloadNeeded();
        return updated;
    }

    /**
     * Marker written when a POM chain changed under the imported model; consumed by Clean Rebuild.
     */
    private Path mavenReloadMarker() {
        return service.cacheDir().resolve("maven-reload-needed");
    }

    private boolean mavenReloadNeeded() {
        return Files.isRegularFile(mavenReloadMarker());
    }

    private void markMavenReloadNeeded() {
        try {
            Files.createDirectories(mavenReloadMarker().getParent());
            Files.writeString(mavenReloadMarker(),
                    "A module POM chain changed since its classpath lock was written; "
                            + "a Clean Rebuild must reload the IDE Maven model.\n",
                    java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // A marker that cannot be written only costs the next clean rebuild its pre-reload; never a build.
        }
    }

    private void clearMavenReloadNeeded() {
        try {
            Files.deleteIfExists(mavenReloadMarker());
        } catch (IOException ignored) {
            // Best effort; a stale marker causes one extra Maven reload, not a wrong compile.
        }
    }

    /**
     * Whether the stored diagnostics look like a classpath/model problem rather than source mistakes. Used only to
     * decide one Maven reload at the start of a clean rebuild; a reload that changes nothing costs a few seconds and
     * never affects a normal build.
     */
    private boolean hasUnresolvedTypeDiagnostics() {
        for (Diagnostic diagnostic : service.diagnostics.snapshot()) {
            String message = diagnostic.message();
            if (message.contains("cannot be resolved") || message.contains("refers to the missing type")) {
                return true;
            }
        }
        return false;
    }

    private boolean reloadModel(long timeoutMillis) {
        Map<String, String> before = classpathFingerprints();
        try {
            com.intellij.openapi.application.ApplicationManager.getApplication().invokeAndWait(() -> {
                com.intellij.openapi.actionSystem.AnAction action =
                        com.intellij.openapi.actionSystem.ActionManager.getInstance().getAction("Maven.Reimport");
                if (action == null) {
                    service.log("Maven.Reimport action is not available; reload the Maven project manually");
                    return;
                }
                com.intellij.openapi.actionSystem.DataContext context =
                        com.intellij.openapi.actionSystem.impl.SimpleDataContext.builder()
                                .add(com.intellij.openapi.actionSystem.CommonDataKeys.PROJECT, service.project)
                                .build();
                action.actionPerformed(com.intellij.openapi.actionSystem.AnActionEvent.createFromAnAction(
                        action, null, "JCodeBuddy", context));
            });
        } catch (Throwable failed) {
            service.log("Could not trigger the IDE Maven reload: " + failed);
            return false;
        }
        long deadline = System.nanoTime() + timeoutMillis * 1_000_000L;
        while (System.nanoTime() < deadline && !service.project.isDisposed()) {
            Map<String, String> now = classpathFingerprints();
            if (!now.isEmpty() && !now.equals(before)) {
                // The imported model now resolves a different classpath; that is the update we were waiting for.
                return true;
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    /** The classpath each module has right now; see {@link ModuleModelReader#classpathFingerprints()}. */
    private Map<String, String> classpathFingerprints() {
        return service.model.classpathFingerprints();
    }

    // ---------------------------------------------------------------- the POM-drift check the events pay for

    /**
     * Whether the reactor's POMs changed since a module's classpath lock was written. A dependency added to any
     * POM in the multi-module tree changes one line of the companion, and the module classpaths must be
     * re-derived before the next compile. The drift marker is written here so the next Clean Rebuild — the only
     * place a Maven reload is paid for — can reload the IDE model; rebuilding the compilers is the caller's job.
     *
     * <p>The read-and-hash of the chain runs only when an event or the session's first pass says the chain may
     * have changed ({@link PomCheckGate}); a pass with no pom.xml event pays one lookup instead.</p>
     */
    boolean pomsChanged() {
        if (!pomCheckGate.owesCheck()) {
            // No pom.xml event since the last full check and no gap to cover: the watcher is content-hashed
            // and project-wide, so the chain cannot have changed without one, and this pass skips the read.
            return false;
        }
        pomCheckGate.clear();
        for (List<IncrementalBuildService.SourceRoot> group : service.sourceGroups()) {
            Path directory = service.moduleDirectory(group.get(0).root());
            if (directory == null) {
                continue;
            }
            Path hashesFile = ClasspathLock.hashFile(directory);
            if (!Files.isRegularFile(hashesFile)) {
                continue;
            }
            String previous;
            try {
                previous = Files.readString(hashesFile, java.nio.charset.StandardCharsets.UTF_8);
            } catch (IOException unreadable) {
                continue;
            }
            if (!ClasspathLock.pomHashes(directory).equals(previous)) {
                service.log("Module POM chain changed since its classpath lock was written: rebuilding compilers and locks");
                // The IDE model may still hold the previous dependency versions; remember that for the next Clean
                // Rebuild, which is the only place a Maven reload is paid for.
                markMavenReloadNeeded();
                return true;
            }
        }
        return false;
    }
}
