package hr.hrg.jetbrains.jcodebuddy.incremental;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.startup.StartupActivity;
import org.jetbrains.annotations.NotNull;

/**
 * Starts the project's incremental build service when the project opens. A project without Java source
 * roots simply does nothing.
 */
public final class JcodeBuddyStartupActivity implements StartupActivity {

    @Override
    public void runActivity(@NotNull Project project) {
        project.getService(IncrementalBuildService.class).start();
        JcodeBuddySettings settings = JcodeBuddySettings.getInstance(project);
        if (settings.isEnabled() && settings.isWarmupEnabled()) {
            // The JIT cannot be told to compile code that has not run, so run the compiler's own path on a tiny
            // fixture once, off the EDT, before the first build needs it.
            CompilerWarmup.start(project, project.getService(IncrementalLogService.class));
        }
    }
}
