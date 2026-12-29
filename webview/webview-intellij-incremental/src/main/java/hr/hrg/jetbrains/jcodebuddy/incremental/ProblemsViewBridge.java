package hr.hrg.jetbrains.jcodebuddy.incremental;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Mirrors compiler diagnostics into the Problems tool window's <b>Project Errors</b> tab.
 *
 * <p>That tab is fed by {@code ProblemsCollector} from {@code ProblemsProvider} implementations, not by
 * {@code WolfTheProblemSolver} (which colours the Project view). Both the interface and the collector live in
 * platform modules that a plugin classloader cannot be assumed to see: an earlier version referenced them directly,
 * and a missing class at that point took the whole build service down — the tool window was empty and the compiler
 * did nothing. Every type is therefore looked up by name, on first use, and every failure is contained: if the
 * Problems view is not reachable, compilation and logging continue and the editor still gets its diagnostics.</p>
 */
final class ProblemsViewBridge {

    private static final Logger LOG = Logger.getInstance(ProblemsViewBridge.class);

    private final Project project;
    private final Consumer<String> log;

    /** Key (path, line, column, message) to the problem object last sent; touched on the EDT only. */
    private final Map<String, Object> published = new LinkedHashMap<>();

    private Object provider;
    private Object collector;
    private boolean unavailable;

    ProblemsViewBridge(Project project, Consumer<String> log) {
        this.project = project;
        this.log = log;
    }

    void publish(Map<Path, List<Diagnostic>> byFile) {
        if (unavailable || byFile.isEmpty() && published.isEmpty()) {
            return;
        }
        ApplicationManager.getApplication().invokeLater(() -> publishNow(byFile));
    }

    private void publishNow(Map<Path, List<Diagnostic>> byFile) {
        if (project.isDisposed()) {
            return;
        }
        try {
            Object target = collector();
            if (target == null) {
                unavailable = true;
                return;
            }
            Map<String, Object> current = new LinkedHashMap<>();
            LocalFileSystem files = LocalFileSystem.getInstance();
            for (Map.Entry<Path, List<Diagnostic>> entry : byFile.entrySet()) {
                VirtualFile file = files.findFileByNioFile(entry.getKey());
                if (file == null) {
                    continue;
                }
                for (Diagnostic diagnostic : entry.getValue()) {
                    String key = file.getPath() + '\u0000' + diagnostic.line() + '\u0000'
                            + diagnostic.column() + '\u0000' + diagnostic.message();
                    current.computeIfAbsent(key, ignored -> fileProblem(file, diagnostic));
                }
            }
            Class<?> problemClass = Class.forName("com.intellij.analysis.problemsView.Problem");
            Method appeared = target.getClass().getMethod("problemAppeared", problemClass);
            Method disappeared = target.getClass().getMethod("problemDisappeared", problemClass);
            for (Map.Entry<String, Object> entry : published.entrySet()) {
                if (!current.containsKey(entry.getKey())) {
                    disappeared.invoke(target, entry.getValue());
                }
            }
            for (Map.Entry<String, Object> entry : current.entrySet()) {
                if (!published.containsKey(entry.getKey())) {
                    appeared.invoke(target, entry.getValue());
                }
            }
            if (!published.keySet().equals(current.keySet())) {
                log.accept("Project problems: " + current.size() + " problem(s) published to the Problems view");
            }
            published.clear();
            published.putAll(current);
        } catch (Throwable unavailableView) {
            // Reflective calls throw InvocationTargetException wrapping the real cause; either way this reporting is
            // optional. Disable it rather than repeating a failing call on every pass.
            unavailable = true;
            // On 2026.3 the collector is an internal module (intellij.platform.lang.impl) that plugin classloaders do
            // not see, so this is a platform limit rather than a fault: errors remain in the editor and Project view.
            LOG.info("Problems view collector is not visible to plugins in this IDE: " + unavailableView);
            log.accept("Problems view is not exposed to plugins on this IDE; errors stay in the editor, "
                    + "the Project view and this log");
        }
    }

    private Object collector() throws Exception {
        if (collector != null) {
            return collector;
        }
        Class<?> collectorInterface = Class.forName("com.intellij.analysis.problemsView.ProblemsCollector");
        Method getInstance = collectorInterface.getMethod("getInstance", Project.class);
        collector = getInstance.invoke(null, project);
        return collector;
    }

    private Object provider() throws Exception {
        if (provider != null) {
            return provider;
        }
        Class<?> providerInterface = Class.forName("com.intellij.analysis.problemsView.ProblemsProvider");
        provider = Proxy.newProxyInstance(providerInterface.getClassLoader(), new Class<?>[]{providerInterface},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getProject" -> project;
                    case "dispose" -> null;
                    case "equals" -> proxy == (arguments == null ? null : arguments[0]);
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "JCodeBuddy problems provider";
                    default -> defaultValue(method.getReturnType());
                });
        return provider;
    }

    private Object fileProblem(VirtualFile file, Diagnostic diagnostic) {
        try {
            Class<?> fileProblemInterface = Class.forName("com.intellij.analysis.problemsView.FileProblem");
            InvocationHandler handler = (proxy, method, arguments) -> {
                switch (method.getName()) {
                    case "getProvider":
                        return provider();
                    case "getFile":
                        return file;
                    case "getText":
                    case "getDescription":
                        return diagnostic.message();
                    case "getGroup":
                        return "JCodeBuddy build";
                    case "getLine":
                        return Math.max(0, diagnostic.line() - 1);
                    case "getColumn":
                        return Math.max(0, diagnostic.column() - 1);
                    case "getIcon":
                    case "getContextGroup":
                        return null;
                    case "equals":
                        return proxy == (arguments == null ? null : arguments[0]);
                    case "hashCode":
                        return System.identityHashCode(proxy);
                    case "toString":
                        return diagnostic.message();
                    default:
                        return defaultValue(method.getReturnType());
                }
            };
            return Proxy.newProxyInstance(fileProblemInterface.getClassLoader(),
                    new Class<?>[]{fileProblemInterface}, handler);
        } catch (ClassNotFoundException absent) {
            throw new IllegalStateException(absent);
        }
    }

    /** A proxy handler must answer every method a caller might invoke, including ones this interface version adds. */
    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return '\0';
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        return 0d;
    }
}
