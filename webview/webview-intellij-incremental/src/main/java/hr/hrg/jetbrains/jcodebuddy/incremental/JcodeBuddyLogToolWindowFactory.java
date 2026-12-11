package hr.hrg.jetbrains.jcodebuddy.incremental;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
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
import javax.swing.text.BadLocationException;
import java.awt.Cursor;
import java.awt.Point;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

    /**
     * A source or build path in a log line, with an optional {@code :line} suffix.
     *
     * <p>Only absolute paths (a drive or a leading slash) are treated as links: a bare file name has no unambiguous
     * target from the tool window, and the failure lines this view produces name absolute paths. Windows paths carry
     * the drive colon, which is why a colon is not allowed inside the path body — that also stops the match at the
     * line number.</p>
     */
    private static final Pattern LOG_PATH = Pattern.compile(
            "((?:[A-Za-z]:)?[\\\\/][^\\s:\"'<>|]*?\\.(?:java|class|txt|log|xml|md|json|properties|kts?|gradle|iml))"
                    + "(?::(\\d+))?");

    record PathHit(String path, int line) {
    }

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
        if (service == null) {
            // A service constructor that throws leaves IntelliJ with a null service and this factory with nothing to
            // drive; the tool window used to come up blank, which reads as "the plugin does nothing". Say what
            // happened and show the lines already in the log instead.
            JTextArea failure = new JTextArea("JCodeBuddy build service did not initialize.\n"
                    + "Open Help > Show Log in Explorer and search for IncrementalBuildService or a "
                    + "NoClassDefFoundError; the log lines captured so far follow.\n\n"
                    + String.join("\n", tail(logs.snapshot(), 200)));
            failure.setEditable(false);
            failure.setLineWrap(false);
            Content content = ContentFactory.getInstance()
                    .createContent(new JScrollPane(failure), "Build log", false);
            toolWindow.getContentManager().addContent(content);
            return;
        }
        // No line wrap, ever: a wrapping JTextArea re-lays the whole document out on every resize, so a long build
        // log made the tool window feel stuck for a second (measured 25.9 ms per resize at 1,000 lines, 0 ms without).
        // The webview does not stall because a browser reflows only what it shows. Long lines scroll horizontally; the
        // document is also trimmed to recent lines, so its cost cannot grow without bound.
        java.util.ArrayDeque<String> pending = new java.util.ArrayDeque<>();
        JTextArea area = new JTextArea();
        area.setEditable(false);
        area.setLineWrap(false);
        area.setWrapStyleWord(false);
        area.setText(String.join("\n", tail(logs.snapshot(), MAX_LOG_LINES)));
        installPathLinks(project, area);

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
        listFailed.setToolTipText("Log one line per failed file; click a path in the log to open it");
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
        updateSetupButtons.run();

        // Every action lives on its own tab, in a fixed grid: three columns, as many rows as needed. A flow layout
        // clipped buttons off the right edge on a narrow tool window; the grid cannot overflow horizontally, and the
        // vertical scroll pane handles a short window.
        JPanel actions = new JPanel(new java.awt.GridLayout(0, 3, 6, 6));
        actions.setBorder(com.intellij.util.ui.JBUI.Borders.empty(8));
        java.util.List<JButton> commandButtons = java.util.List.of(enable, rebuild, rebuildAllEcj, cleanRebuild,
                retryFailed, listFailed, dumpChanged, stopWatch, startWatch, reconnect, refreshRoots, refreshErrors,
                gitignore, watchRoot, diagnose, detailedClasspath, listRoots, openLog, clearLog);
        for (JButton button : commandButtons) {
            actions.add(button);
        }
        JScrollPane actionsScroll = new JScrollPane(actions);
        actionsScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        actionsScroll.setBorder(null);
        Content actionsContent = ContentFactory.getInstance().createContent(actionsScroll, "Actions", false);

        JPanel panel = new JPanel(new BorderLayout());
        panel.add(new JScrollPane(area), BorderLayout.CENTER);
        Content content = ContentFactory.getInstance().createContent(panel, "Build log", false);
        Disposable disposable = Disposer.newDisposable("JCodeBuddy Build log");
        content.setDisposer(disposable);
        Disposer.register(disposable, new Disposable() {
            @Override
            public void dispose() {
                logs.removeListener(listener);
            }
        });
        // The same list component as the JCB tab in the Problems tool window: one implementation, so the two places a
        // developer looks for compiler errors behave and look the same, and both stay current without a refresh.
        JcodeBuddyErrorsPanel errorsPanel = new JcodeBuddyErrorsPanel(project);
        Content errorContent = ContentFactory.getInstance().createContent(errorsPanel, "Errors", false);
        errorContent.setDisposer(errorsPanel);
        errorsPanel.setTitleUpdater(
                count -> errorContent.setDisplayName(count == 0 ? "Errors" : "Errors (" + count + ")"));

        // Build state belongs to the tool window's title/stripe and to every tab label, where the platform draws
        // icons — not to a dot inside the content that scrolls away with the actions. Keep the window's own icon and
        // put the state dot in its corner; replacing the icon outright made the stripe button unrecognisable.
        javax.swing.Icon baseIcon = toolWindow.getIcon();
        if (baseIcon == null) {
            baseIcon = com.intellij.icons.AllIcons.Toolwindows.ToolWindowBuild;
        }
        content.putUserData(com.intellij.openapi.wm.ToolWindow.SHOW_CONTENT_ICON, Boolean.TRUE);
        errorContent.putUserData(com.intellij.openapi.wm.ToolWindow.SHOW_CONTENT_ICON, Boolean.TRUE);
        actionsContent.putUserData(com.intellij.openapi.wm.ToolWindow.SHOW_CONTENT_ICON, Boolean.TRUE);
        javax.swing.Icon initialBase = baseIcon;
        // Status and a command menu in the title row, next to the tab labels. The status button there is its own
        // black-ringed state circle (not the tool window icon), because that row is where a small colored indicator
        // is readable; the stripe button keeps the tool window icon with the dot in its corner.
        javax.swing.JPopupMenu commands = new javax.swing.JPopupMenu();
        for (JButton button : commandButtons) {
            javax.swing.JMenuItem item = new javax.swing.JMenuItem(button.getText());
            item.setToolTipText(button.getToolTipText());
            item.addActionListener(event -> button.doClick());
            commands.add(item);
        }
        AnAction menuAction = new AnAction("Commands", "All JCodeBuddy commands", com.intellij.icons.AllIcons.Actions.More) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent event) {
                java.awt.Component source = event.getInputEvent() == null
                        ? null : event.getInputEvent().getComponent();
                if (source == null) {
                    source = toolWindow.getComponent();
                }
                if (source == null) {
                    return;
                }
                if (event.getInputEvent() instanceof java.awt.event.MouseEvent mouse) {
                    commands.show(source, mouse.getX(), mouse.getY());
                } else {
                    commands.show(source, 0, source.getHeight());
                }
            }

            @Override
            public @NotNull ActionUpdateThread getActionUpdateThread() {
                return ActionUpdateThread.EDT;
            }
        };
        // Two places, because the platform hides title actions while the window is not hovered: the title row shows
        // the state circle where the tool window's own icon sits, and the stripe button (always visible) carries the
        // same circle as a badge over the tool-window icon.
        toolWindow.setTitleActions(java.util.List.of(menuAction));
        java.util.concurrent.atomic.AtomicReference<java.awt.Color> shownState = new java.util.concurrent.atomic.AtomicReference<>();
        Runnable applyStatus = () -> {
            try {
                java.awt.Color color = currentStatusColor(service);
                String tip = currentStatusText(service);
                // The only status indicator in the panel is the Build log tab's icon: a black circle with the state
                // colour inside. Errors and Actions keep no icon, and the standalone title-row circle is gone.
                toolWindow.setIcon(statusOverlay(initialBase, color));
                content.setIcon(statusCircle(color));
                if (!color.equals(shownState.get())) {
                    shownState.set(color);
                    logs.add("Build status: " + tip);
                }
                java.awt.Component stripe = toolWindow.getComponent();
                if (stripe != null) {
                    stripe.repaint();
                }
            } catch (Throwable failed) {
                // Never let a paint helper kill the timer silently; one line in the log names the cause.
                logs.add("Build status update failed: " + failed);
            }
        };
        applyStatus.run();
        // Build start/finish lines update the indicator immediately; the 500 ms timer is only the fallback for states
        // that do not log (for example a pass that ends without an "Incremental compile" summary).
        Consumer<String> statusListener = line -> {
            if (line.startsWith("Clean rebuild requested") || line.startsWith("Full compile")
                    || line.startsWith("Compile FAILED") || line.startsWith("Compile OK")
                    || line.startsWith("Incremental compile") || line.startsWith("Full build")
                    || line.startsWith("Hash-driven compile")) {
                ApplicationManager.getApplication().invokeLater(applyStatus);
            }
        };
        logs.addListener(statusListener);
        Disposer.register(disposable, (Disposable) () -> logs.removeListener(statusListener));
        javax.swing.Timer stateTimer = new javax.swing.Timer(500, event -> applyStatus.run());
        stateTimer.setInitialDelay(0);
        stateTimer.start();
        Disposer.register(disposable, (Disposable) stateTimer::stop);

        toolWindow.getContentManager().addContent(content);
        toolWindow.getContentManager().addContent(errorContent);
        toolWindow.getContentManager().addContent(actionsContent);
    }

    /**
     * The tool window's own icon with a state dot in the bottom-right corner, ringed in black so the dot stays visible
     * when the platform paints the button highlighted (the blue selected-stripe background).
     */
    private static javax.swing.Icon statusOverlay(javax.swing.Icon base, java.awt.Color color) {
        int width = Math.max(16, Math.max(base.getIconWidth(), base.getIconHeight()));
        int height = width;
        java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(width, height,
                java.awt.image.BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING,
                    java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                    java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            base.paintIcon(new javax.swing.JLabel(), g, 0, 0);
            // A badge, not a dot: half the icon's width, so it reads on a 16 px stripe button and at 2x scale alike.
            int dot = Math.max(com.intellij.ui.scale.JBUIScale.scale(9), width / 2);
            int ring = Math.max(com.intellij.ui.scale.JBUIScale.scale(2), width / 12);
            int x = width - dot;
            int y = height - dot;
            g.setColor(java.awt.Color.BLACK);
            g.fillOval(x - ring, y - ring, dot + ring * 2, dot + ring * 2);
            g.setColor(color);
            g.fillOval(x, y, dot, dot);
        } finally {
            g.dispose();
        }
        return new com.intellij.openapi.util.ScalableIcon() {
            @Override
            public void paintIcon(java.awt.Component component, java.awt.Graphics graphics, int x, int y) {
                graphics.drawImage(image, x, y, null);
            }

            @Override
            public int getIconWidth() {
                return width;
            }

            @Override
            public int getIconHeight() {
                return height;
            }

            @Override
            public javax.swing.Icon scale(float scale) {
                return this;
            }

            @Override
            public float getScale() {
                return 1.0f;
            }
        };
    }

    private static java.awt.Color currentStatusColor(IncrementalBuildService service) {
        if (service.isBuildRunning()) {
            return new java.awt.Color(0xFFC400);
        }
        return service.lastBuildOk() ? new java.awt.Color(0x2E7D32) : new java.awt.Color(0xC62828);
    }

    private static String currentStatusText(IncrementalBuildService service) {
        if (service.isBuildRunning()) {
            return "Building…";
        }
        return service.lastBuildOk() ? "Idle, last build OK" : "Last build failed";
    }

    /** The title-row status indicator: a black circle with the state colour filled inside it. */
    private static javax.swing.Icon statusCircle(java.awt.Color color) {
        int size = com.intellij.ui.scale.JBUIScale.scale(14);
        int inner = com.intellij.ui.scale.JBUIScale.scale(8);
        int offset = (size - inner) / 2;
        java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(size, size,
                java.awt.image.BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING,
                    java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(java.awt.Color.BLACK);
            g.fillOval(0, 0, size, size);
            g.setColor(color);
            g.fillOval(offset, offset, inner, inner);
        } finally {
            g.dispose();
        }
        return new com.intellij.openapi.util.ScalableIcon() {
            @Override
            public void paintIcon(java.awt.Component component, java.awt.Graphics graphics, int x, int y) {
                graphics.drawImage(image, x, y, null);
            }

            @Override
            public int getIconWidth() {
                return size;
            }

            @Override
            public int getIconHeight() {
                return size;
            }

            @Override
            public javax.swing.Icon scale(float scale) {
                return this;
            }

            @Override
            public float getScale() {
                return 1.0f;
            }
        };
    }

    /** Runs {@code work} on the dispatch thread and returns its value, waiting for it. */
    private static <T> T runOnEdt(java.util.function.Supplier<T> work) {
        java.util.concurrent.atomic.AtomicReference<T> result =
                new java.util.concurrent.atomic.AtomicReference<>();
        ApplicationManager.getApplication().invokeAndWait(() -> result.set(work.get()));
        return result.get();
    }

    /**
     * Makes absolute paths in the log clickable: hand cursor and a tooltip while over one, and a click opens the file
     * at the named line. A plain text area cannot carry real hyperlinks, and an HTML editor pane would re-lay out the
     * document on every append — the exact interaction this view was measured to avoid. Hit-testing the line under the
     * pointer keeps the append-only text area and still gives the one behaviour that matters.
     */
    private static void installPathLinks(Project project, JTextArea area) {
        MouseAdapter links = new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                if (event.getButton() == MouseEvent.BUTTON1) {
                    openPathAt(project, area, event.getPoint());
                }
            }

            @Override
            public void mouseMoved(MouseEvent event) {
                PathHit hit = pathAt(area, event.getPoint());
                area.setCursor(Cursor.getPredefinedCursor(
                        hit == null ? Cursor.TEXT_CURSOR : Cursor.HAND_CURSOR));
                area.setToolTipText(hit == null ? null
                        : hit.path() + (hit.line() > 1 ? ":" + hit.line() : ""));
            }
        };
        area.addMouseListener(links);
        area.addMouseMotionListener(links);
    }

    private static void openPathAt(Project project, JTextArea area, Point point) {
        PathHit hit = pathAt(area, point);
        if (hit == null) {
            return;
        }
        VirtualFile file = LocalFileSystem.getInstance().findFileByPath(hit.path().replace('\\', '/'));
        if (file == null) {
            return;
        }
        new OpenFileDescriptor(project, file, Math.max(0, hit.line() - 1), 0).navigate(true);
    }

    /** The path and line under a point, or null when the pointer is not over one. */
    private static PathHit pathAt(JTextArea area, Point point) {
        int offset = area.viewToModel2D(point);
        if (offset < 0) {
            return null;
        }
        try {
            int lineIndex = area.getLineOfOffset(offset);
            int start = area.getLineStartOffset(lineIndex);
            String text = area.getText(start, area.getLineEndOffset(lineIndex) - start);
            return pathInLine(text, offset - start);
        } catch (BadLocationException ignored) {
            // A trimmed document can shift a line between the point and the read; nothing to open.
        }
        return null;
    }

    /** The path under {@code column} in one log line, or null; separated from the widget so it can be tested. */
    static PathHit pathInLine(String text, int column) {
        Matcher matcher = LOG_PATH.matcher(text);
        while (matcher.find()) {
            // The whole match is clickable, including a :line suffix: clicking the line number should still open it.
            if (column >= matcher.start() && column < matcher.end()) {
                String line = matcher.group(2);
                return new PathHit(matcher.group(1), line == null ? 1 : Integer.parseInt(line));
            }
        }
        return null;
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
