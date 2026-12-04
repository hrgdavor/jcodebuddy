package hr.hrg.jetbrains.jcodebuddy.incremental;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentFactory;
import org.jetbrains.annotations.NotNull;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import java.awt.BorderLayout;
import java.awt.Desktop;
import java.awt.FlowLayout;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;
import javax.swing.JPanel;

/**
 * The <b>JCodeBuddy Build</b> tool window: a readable, copyable log of source-root discovery, module
 * classpaths, daemon attachment, batches, compiles and failures. The same messages also go to
 * IntelliJ's {@code idea.log}.
 *
 * <p>The toolbar is also the loop's control panel. <b>Rebuild</b>, <b>Stop Watch</b> and <b>Start Watch</b>
 * are the three actions an external Maven run needs: stop the subscription, let Maven rewrite sources and
 * class outputs, rebuild, then start the watch again.</p>
 */
public final class JcodeBuddyLogToolWindowFactory implements ToolWindowFactory, DumbAware {

    static final String ID = "JCodeBuddy Build";

    /** How many lines the view keeps. The file log keeps everything; this is what makes a resize cheap. */
    private static final int MAX_LOG_LINES = 2_000;

    /** One line's cap, so a dumped classpath cannot make a single row enormous. */
    private static final int MAX_LINE_CHARS = 4_000;

    private static java.util.List<String> tail(java.util.List<String> lines, int keep) {
        if (lines.size() <= keep) {
            return lines;
        }
        return new java.util.ArrayList<>(lines.subList(lines.size() - keep, lines.size()));
    }

    private static String capLine(String line) {
        if (line.length() <= MAX_LINE_CHARS) {
            return line;
        }
        return line.substring(0, MAX_LINE_CHARS) + " [truncated, see the log file]";
    }

    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow toolWindow) {
        IncrementalLogService logs = IncrementalLogService.getInstance(project);
        IncrementalBuildService service = project.getService(IncrementalBuildService.class);
        // No line wrap, ever: a wrapping JTextArea re-lays the whole document out on every resize, so a long build
        // log made the tool window feel stuck for a second (measured 25.9 ms per resize at 1,000 lines, 0 ms without).
        // The webview does not stall because a browser reflows only what it shows. Long lines scroll horizontally; the
        // document is also trimmed to recent lines, so its cost cannot grow without bound.
        java.util.ArrayDeque<String> pending = new java.util.ArrayDeque<>();
        JTextArea area = new JTextArea();
        area.setEditable(false);
        area.setLineWrap(false);
        area.setWrapStyleWord(false);
        area.setText(String.join("`n", tail(logs.snapshot(), MAX_LOG_LINES)));

        JButton rebuild = new JButton("Rebuild");
        rebuild.setToolTipText("Compile every source root again");
        rebuild.addActionListener(event -> service.rebuild());
        JButton rebuildAllEcj = new JButton("Rebuild All (ECJ)");
        rebuildAllEcj.setToolTipText("Recompile every source and rewrite any class file whose bytes differ from "
                + "this compiler's output — restores the plugin's bytecode after Maven wrote its own");
        rebuildAllEcj.addActionListener(event -> service.rebuildAllEcj());
        JButton cleanRebuild = new JButton("Clean Rebuild");
        cleanRebuild.setToolTipText("Full-build measurement: delete every compiled class file under the module "
                + "outputs, then compile everything in one batch with no reuse. The log line is the honest "
                + "from-scratch number to compare against Rebuild All (ECJ)");
        cleanRebuild.addActionListener(event -> service.cleanRebuild());
        JButton retryFailed = new JButton("Retry Failed");
        retryFailed.setToolTipText("Retry only the files currently marked as failed, across all roots");
        retryFailed.addActionListener(event -> service.retryFailed());
        JButton listFailed = new JButton("List Failed");
        listFailed.setToolTipText("Log every failed file and its compiler diagnostic; copy from this log");
        listFailed.addActionListener(event -> service.listFailed());
        JButton dumpChanged = new JButton("Dump Changed");
        dumpChanged.setToolTipText("List the files behind the last pass's counts — changed/deleted sources and "
                + "changed/unchanged class files. The log shows the first lines; the full list goes to "
                + "last-pass.txt in the folder Open Log Folder opens");
        dumpChanged.addActionListener(event -> service.dumpChanged());
        JButton stopWatch = new JButton("Stop Watch");
        stopWatch.setToolTipText("Drop the fs-meta subscription so Maven or a generator can rewrite sources "
                + "and class outputs; Rebuild and Start Watch stay available");
        stopWatch.addActionListener(event -> service.pauseWatch());
        JButton startWatch = new JButton("Start Watch");
        startWatch.setToolTipText("Re-subscribe to fs-meta and replay every batch recorded while the watch "
                + "was stopped");
        startWatch.addActionListener(event -> service.resumeWatch());
        JButton reconnect = new JButton("Reconnect fs-meta");
        reconnect.setToolTipText("Drop the current fs-meta subscription and retry daemon discovery");
        reconnect.addActionListener(event -> service.reconnectFsMeta());
        JButton detailedClasspath = new JButton("Detailed Classpath");
        detailedClasspath.setToolTipText("Log every module classpath entry; normal startup logs counts only");
        detailedClasspath.addActionListener(event -> service.logDetailedClasspath());
        JButton refreshRoots = new JButton("Refresh Roots");
        refreshRoots.setToolTipText("Re-scan modules after a branch/submodule change");
        refreshRoots.addActionListener(event -> service.refreshRoots());
        JButton refreshErrors = new JButton("Refresh Errors");
        refreshErrors.setToolTipText("Re-run editor highlighting and clear stale Project-view problem marks; "
                + "no compile");
        refreshErrors.addActionListener(event -> service.refreshErrors());
        JButton listRoots = new JButton("List Roots");
        listRoots.setToolTipText("Log the currently available source roots and outputs");
        listRoots.addActionListener(event -> service.listRoots());
        JButton openLog = new JButton("Open Log Folder");
        openLog.setToolTipText("Open " + logs.file().getParent() + " in the file explorer");
        openLog.addActionListener(event -> openLogFolder(project, logs));
        JButton clearLog = new JButton("Clear Log");
        clearLog.setToolTipText("Clear the in-memory and file build log");
        clearLog.addActionListener(event -> {
            logs.clear();
            area.setText("");
            area.setCaretPosition(0);
        });

        Runnable updateWatchButtons = () -> {
            boolean paused = service.isWatchPaused();
            stopWatch.setEnabled(!paused);
            startWatch.setEnabled(paused);
        };
        Consumer<String> listener = line -> {
            synchronized (pending) {
                pending.addLast(line);
                // A single pathological line (a dumped classpath entry) must not make the view wrap forever.
                while (pending.size() > MAX_LOG_LINES) {
                    pending.removeFirst();
                }
            }
        };
        logs.addListener(listener);
        // One flush per 120 ms: the lines are appended in a single insertion, so a burst costs one layout pass.
        javax.swing.Timer flush = new javax.swing.Timer(120, event -> {
            java.util.List<String> batch = new java.util.ArrayList<>();
            synchronized (pending) {
                while (!pending.isEmpty()) {
                    batch.add(pending.removeFirst());
                }
            }
            if (batch.isEmpty()) {
                return;
            }
            StringBuilder appended = new StringBuilder();
            for (String line : batch) {
                appended.append(capLine(line)).append('\n');
            }
            javax.swing.text.Document document = area.getDocument();
            try {
                area.append(appended.toString());
                int excess = area.getLineCount() - MAX_LOG_LINES;
                if (excess > 0) {
                    int cut = area.getLineStartOffset(Math.min(excess, area.getLineCount() - 1));
                    document.remove(0, cut);
                }
            } catch (javax.swing.text.BadLocationException ignored) {
                // A trimmed document is still a readable one; the file log holds the full text.
            }
            area.setCaretPosition(document.getLength());
            updateWatchButtons.run();
        });
        flush.start();
        updateWatchButtons.run();

        JPanel actionRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        actionRow.add(rebuild);
        actionRow.add(rebuildAllEcj);
        actionRow.add(cleanRebuild);
        actionRow.add(retryFailed);
        actionRow.add(listFailed);
        actionRow.add(dumpChanged);
        actionRow.add(stopWatch);
        actionRow.add(startWatch);

        JPanel watchRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        watchRow.add(reconnect);
        watchRow.add(refreshRoots);
        watchRow.add(refreshErrors);

        JcodeBuddySettings settings = JcodeBuddySettings.getInstance(project);
        JButton enable = new JButton("Enable for this project");
        enable.setToolTipText("Turn on the incremental build for this project. Nothing is written to the project "
                + "until you answer the two setup offers that follow");
        JButton gitignore = new JButton("Add to .gitignore");
        gitignore.setToolTipText("Offer to ignore the generated cache and the local tool socket "
                + "(.jcodebuddy/cache/, .jcodebuddy/ipc/) so a checkout never commits them");
        JButton watchRoot = new JButton("Watch project root");
        watchRoot.setToolTipText("Offer to add this project root to the fs-meta daemon (fsmeta root add), so the "
                + "watch can report changes instead of the plugin having none");
        JButton diagnose = new JButton("Diagnose");
        diagnose.setToolTipText("Check the build state for the regressions this plugin has already had: "
                + "class-hash store versus disk, source ledger, output stamps, classes no source can regenerate, "
                + "Problems-view markers versus compiler diagnostics. Reads only; writes the full report under "
                + ".jcodebuddy/cache");
        diagnose.addActionListener(event -> service.diagnose());

        Runnable updateSetupButtons = () -> {
            boolean enabled = settings.isEnabled();
            enable.setVisible(!enabled);
            gitignore.setEnabled(enabled);
            watchRoot.setEnabled(enabled);
        };

        enable.addActionListener(event -> {
            settings.setEnabled(true);
            service.applyEnabledState();
            service.log("Enabled incremental build for this project");
            updateSetupButtons.run();
            ProjectSetupActions.notify(project, "JCodeBuddy incremental build is enabled for this project.",
                    com.intellij.notification.NotificationType.INFORMATION);
        });

        gitignore.addActionListener(event -> {
            Path root = project.getBasePath() == null ? null : Path.of(project.getBasePath());
            if (root == null) {
                return;
            }
            java.util.List<String> missing = ProjectSetupActions.missingGitignoreEntries(root);
            if (missing.isEmpty()) {
                service.log(".gitignore already ignores " + ProjectSetupActions.GITIGNORE_ENTRIES);
                ProjectSetupActions.notify(project, "This project's .gitignore already covers the generated cache "
                        + "and the tool socket.", com.intellij.notification.NotificationType.INFORMATION);
                return;
            }
            String question = "Add these entries to .gitignore?\n\n" + String.join("\n", missing)
                    + "\n\n" + root.resolve(".gitignore");
            if (Messages.showYesNoDialog(project, question, "JCodeBuddy: update .gitignore",
                    Messages.getQuestionIcon()) != Messages.YES) {
                return;
            }
            ApplicationManager.getApplication().executeOnPooledThread(() -> {
                try {
                    java.util.List<String> written = ProjectSetupActions.appendGitignore(root, missing);
                    service.log(".gitignore: added " + written);
                    runOnEdt(() -> ProjectSetupActions.notify(project,
                            "Added to .gitignore: " + String.join(", ", written),
                            com.intellij.notification.NotificationType.INFORMATION));
                } catch (IOException failed) {
                    service.log(".gitignore not updated: " + failed);
                    runOnEdt(() -> ProjectSetupActions.notify(project,
                            "Cannot update .gitignore: " + failed.getMessage(),
                            com.intellij.notification.NotificationType.WARNING));
                }
            });
        });

        watchRoot.addActionListener(event -> {
            Path root = project.getBasePath() == null ? null : Path.of(project.getBasePath());
            if (root == null) {
                return;
            }
            ApplicationManager.getApplication().executeOnPooledThread(() -> {
                if (ProjectSetupActions.daemonServes(root)) {
                    service.log("fs-meta already serves " + root);
                    runOnEdt(() -> ProjectSetupActions.notify(project,
                            "fs-meta already serves this project root.",
                            com.intellij.notification.NotificationType.INFORMATION));
                    return;
                }
                String binary = ProjectSetupActions.findFsmetaBinary();
                if (binary == null) {
                    service.log("No fsmeta binary found (FSMETA_BIN, ../fs-meta/zig-out/bin/fsmeta, PATH)");
                    runOnEdt(() -> ProjectSetupActions.notify(project,
                            "No fsmeta binary found. Set FSMETA_BIN or put fsmeta on PATH, then start the daemon.",
                            com.intellij.notification.NotificationType.WARNING));
                    return;
                }
                String question = "Add this project root to the fs-meta daemon?\n\n" + root + "\n\n" + binary
                        + " root add <root>";
                if (runOnEdt(() -> Messages.showYesNoDialog(project, question,
                        "JCodeBuddy: watch project root", Messages.getQuestionIcon()) != Messages.YES)) {
                    return;
                }
                String output = ProjectSetupActions.addRootToDaemon(root, service::log);
                service.log("fsmeta root add: " + output);
                runOnEdt(() -> ProjectSetupActions.notify(project,
                        output == null ? "No fsmeta binary found." : ("fsmeta root add: " + output),
                        com.intellij.notification.NotificationType.INFORMATION));
            });
        });
        JPanel utilityRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        utilityRow.add(enable);
        utilityRow.add(gitignore);
        utilityRow.add(watchRoot);
        utilityRow.add(diagnose);
        utilityRow.add(detailedClasspath);
        utilityRow.add(listRoots);
        utilityRow.add(openLog);
        utilityRow.add(clearLog);

        JLabel buildState = new JLabel("\u25CF");
        buildState.setForeground(new java.awt.Color(0x2E7D32));
        buildState.setToolTipText("Idle, last build OK");
        javax.swing.Timer stateTimer = new javax.swing.Timer(500, event -> {
            boolean running = service.isBuildRunning();
            java.awt.Color color;
            String tip;
            if (running) {
                color = new java.awt.Color(0xFFC400); // yellow while building
                tip = "Building…";
            } else if (!service.lastBuildOk()) {
                color = new java.awt.Color(0xC62828);
                tip = "Last build failed";
            } else {
                color = new java.awt.Color(0x2E7D32);
                tip = "Idle, last build OK";
            }
            if (!color.equals(buildState.getForeground()) || !tip.equals(buildState.getToolTipText())) {
                buildState.setForeground(color);
                buildState.setToolTipText(tip);
            }
        });
        stateTimer.start();

        JPanel toolbar = new JPanel();
        toolbar.setLayout(new javax.swing.BoxLayout(toolbar, javax.swing.BoxLayout.Y_AXIS));
        JPanel stateRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        stateRow.add(buildState);
        toolbar.add(stateRow);
        toolbar.add(actionRow);
        toolbar.add(watchRow);
        toolbar.add(utilityRow);

        updateSetupButtons.run();
        JPanel panel = new JPanel(new BorderLayout());
        panel.add(toolbar, BorderLayout.NORTH);
        panel.add(new JScrollPane(area), BorderLayout.CENTER);
        Content content = ContentFactory.getInstance().createContent(panel, "Build log", false);
        Disposable disposable = Disposer.newDisposable("JCodeBuddy Build log");
        content.setDisposer(disposable);
        Disposer.register(disposable, new Disposable() {
            @Override
            public void dispose() {
                logs.removeListener(listener);
                stateTimer.stop();
            }
        });
        toolWindow.getContentManager().addContent(content);
    }

    /** Runs {@code work} on the dispatch thread and returns its value, waiting for it. */
    private static <T> T runOnEdt(java.util.function.Supplier<T> work) {
        java.util.concurrent.atomic.AtomicReference<T> result =
                new java.util.concurrent.atomic.AtomicReference<>();
        ApplicationManager.getApplication().invokeAndWait(() -> result.set(work.get()));
        return result.get();
    }

    /** Runs {@code work} on the dispatch thread. */
    private static void runOnEdt(Runnable work) {
        ApplicationManager.getApplication().invokeLater(work);
    }

    private static void openLogFolder(Project project, IncrementalLogService logs) {
        logs.ensureDirectory();
        Path folder = logs.file().getParent();
        if (folder == null) {
            folder = logs.file().toAbsolutePath().getParent();
        }
        try {
            Files.createDirectories(folder);
            if (!Desktop.isDesktopSupported()
                    || !Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Messages.showErrorDialog(project, "The system file explorer is not available.",
                        "Open JCodeBuddy Log");
                return;
            }
            Desktop.getDesktop().open(folder.toFile());
        } catch (IOException | UnsupportedOperationException failed) {
            Messages.showErrorDialog(project, "Cannot open " + folder + ": " + failed,
                    "Open JCodeBuddy Log");
        }
    }
}
