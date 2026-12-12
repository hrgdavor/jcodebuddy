package hr.hrg.jetbrains.jcodebuddy.incremental;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.startup.StartupActivity;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.openapi.wm.ex.ToolWindowManagerListener;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentFactory;
import com.intellij.ui.content.ContentManager;
import org.jetbrains.annotations.NotNull;

/**
 * Starts the project's incremental build service when the project opens. A project without Java source
 * roots simply does nothing.
 */
public final class JcodeBuddyStartupActivity implements StartupActivity {

    /** The Problems tool window's real id ({@code ProblemsView.ID}); its title is "Problems", the id is not. */
    private static final String PROBLEMS_WINDOW_ID = "Problems View";

    @Override
    public void runActivity(@NotNull Project project) {
        project.getService(IncrementalBuildService.class).start();
        disableIdeAutoBuild(project);
        installProblemsTab(project);
        JcodeBuddySettings settings = JcodeBuddySettings.getInstance(project);
        if (settings.isEnabled() && settings.isWarmupEnabled()) {
            // The JIT cannot be told to compile code that has not run, so run the compiler's own path on a tiny
            // fixture once, off the EDT, before the first build needs it.
            CompilerWarmup.start(project, project.getService(IncrementalLogService.class));
        }
    }

    /**
     * The IDE's own JPS build must not run beside this compiler: it writes its own class files and leaves javac errors
     * in the Problems view's Project Errors tab that this compiler then contradicts. Turning its auto-build off is
     * the only supported way to stop it.
     */
    private static void disableIdeAutoBuild(Project project) {
        try {
            // The compiler module is not on the plugin's compile class path, but it is a runtime module parent.
            Class<?> configurationClass = Class.forName("com.intellij.compiler.CompilerWorkspaceConfiguration");
            Object configuration = configurationClass.getMethod("getInstance", Project.class).invoke(null, project);
            java.lang.reflect.Field autoBuild = configurationClass.getField("MAKE_PROJECT_ON_SAVE");
            if (autoBuild.getBoolean(configuration)) {
                autoBuild.setBoolean(configuration, false);
                project.getService(IncrementalLogService.class).add(
                        "Disabled IDE auto-build: JCodeBuddy compiles this project");
            }
        } catch (Throwable unavailable) {
            project.getService(IncrementalLogService.class)
                    .add("IDE auto-build setting not reachable: " + unavailable);
        }
    }

    /**
     * Adds the <b>JCodeBuddy</b> tab to the platform Problems tool window.
     *
     * <p>The Problems view's own panel-provider extension point is declared against an interface from an internal
     * platform module that third-party plugin class loaders do not include (verified: the class cannot be loaded from
     * the plugin class loader). A tool window is a content manager, though, and that API is public: adding a content
     * gives the same visible tab without depending on internals.</p>
     */
    private static void installProblemsTab(Project project) {
        IncrementalLogService logs = project.getService(IncrementalLogService.class);
        // The Problems window's own factory (ProblemsView) builds its contents the first time it is shown; a content
        // added before that can be dropped. Add ours when the window appears, and once now in case it is already up.
        ApplicationManager.getApplication().getMessageBus().connect(project)
                .subscribe(ToolWindowManagerListener.TOPIC, new ToolWindowManagerListener() {
                    @Override
                    public void toolWindowShown(@NotNull ToolWindow toolWindow) {
                        if (PROBLEMS_WINDOW_ID.equals(toolWindow.getId())) {
                            ApplicationManager.getApplication().invokeLater(
                                    () -> addProblemsTab(project, toolWindow, logs, true));
                        }
                    }
                });
        ApplicationManager.getApplication().invokeLater(() -> {
            ToolWindow window = ToolWindowManager.getInstance(project).getToolWindow(PROBLEMS_WINDOW_ID);
            if (window != null) {
                addProblemsTab(project, window, logs, true);
            }
        });
    }

    private static void addProblemsTab(Project project, ToolWindow window, IncrementalLogService logs, boolean retry) {
        if (project.isDisposed()) {
            return;
        }
        try {
            ContentManager manager = window.getContentManager();
            if (hasJcbTab(manager)) {
                return;
            }
            if (manager.getContentCount() == 0) {
                // The window is registered but its factory has not built the built-in tabs yet. Adding now would race
                // it; retry once shortly after the factory has run.
                if (retry) {
                    javax.swing.Timer later = new javax.swing.Timer(1_000,
                            event -> addProblemsTab(project, window, logs, false));
                    later.setRepeats(false);
                    later.start();
                }
                return;
            }
            JcodeBuddyErrorsPanel panel = new JcodeBuddyErrorsPanel(project);
            Content content = ContentFactory.getInstance().createContent(panel, "JCB", false);
            content.setDisposer(panel);
            panel.setTitleUpdater(count -> content.setDisplayName(count == 0 ? "JCB" : "JCB (" + count + ")"));
            manager.addContent(content);
            logs.add("Added JCB tab to the Problems tool window");
        } catch (RuntimeException failed) {
            logs.add("Cannot add the JCB tab to the Problems tool window: " + failed);
        }
    }

    private static boolean hasJcbTab(ContentManager manager) {
        for (Content content : manager.getContents()) {
            if (content.getDisplayName() != null && content.getDisplayName().startsWith("JCB")) {
                return true;
            }
        }
        return false;
    }
}
