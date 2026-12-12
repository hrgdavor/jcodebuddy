package hr.hrg.jetbrains.jcodebuddy.incremental;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Removes stale problems that IntelliJ's own compiler left in the Problems view's <b>Project Errors</b> tab.
 *
 * <p>When the IDE's JPS build fails once (for example before the generated sources exist), the errors are kept by the
 * platform's problems provider and stay in the tab even after the ECJ loop compiles every file cleanly. The platform
 * clears them only on its next build of the same scope, which this plugin deliberately never runs. The API that holds
 * them ({@code ProblemsCollector}) sits in an internal platform module; it is reached by name through the class loader
 * of a module that does depend on it, and every failure is contained — clearing is optional, compilation is not.</p>
 */
final class IdeProblemsCleaner {

    private static boolean unavailable;

    private IdeProblemsCleaner() {
    }

    static void clearObsolete(Project project, Collection<Path> compiled, Set<Path> stillBroken, Consumer<String> log) {
        if (unavailable || project.isDisposed()) {
            return;
        }
        try {
            Class<?> collectorInterface = load("com.intellij.analysis.problemsView.ProblemsCollector");
            if (collectorInterface == null) {
                unavailable = true;
                log.accept("IDE build problems are not reachable from this plugin; Project Errors may keep stale entries");
                return;
            }
            Object collector = collectorInterface.getMethod("getInstance", Project.class).invoke(null, project);
            if (collector == null) {
                return;
            }
            Class<?> problemClass = load("com.intellij.analysis.problemsView.Problem");
            if (problemClass == null) {
                unavailable = true;
                return;
            }
            Method disappeared = collectorInterface.getMethod("problemDisappeared", problemClass);
            Method fileProblems = collectorInterface.getMethod("getFileProblems", VirtualFile.class);
            LocalFileSystem files = LocalFileSystem.getInstance();
            int removed = 0;
            for (Path path : compiled) {
                if (stillBroken.contains(path)) {
                    continue;
                }
                VirtualFile file = files.findFileByNioFile(path);
                if (file == null) {
                    continue;
                }
                Object found = fileProblems.invoke(collector, file);
                if (!(found instanceof Collection<?> problems)) {
                    continue;
                }
                for (Object problem : problems) {
                    disappeared.invoke(collector, problem);
                    removed++;
                }
            }
            if (removed > 0) {
                log.accept("Cleared " + removed + " stale IDE build problem(s) for files this compiler built cleanly");
            }
        } catch (Throwable failed) {
            // One line, once: a missing internal API must never affect a build.
            unavailable = true;
            log.accept("IDE build problems cannot be cleared on this IDE: " + failed);
        }
    }

    private static Class<?> load(String name) {
        ClassLoader[] candidates = {IdeProblemsCleaner.class.getClassLoader(),
                com.intellij.openapi.application.ApplicationManager.getApplication().getClass().getClassLoader(),
                Thread.currentThread().getContextClassLoader()};
        for (ClassLoader loader : candidates) {
            try {
                return Class.forName(name, false, loader);
            } catch (ClassNotFoundException | LinkageError ignored) {
                // Try the next loader.
            }
        }
        return null;
    }
}
