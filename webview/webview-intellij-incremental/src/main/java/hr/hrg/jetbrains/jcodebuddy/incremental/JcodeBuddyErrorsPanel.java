package hr.hrg.jetbrains.jcodebuddy.incremental;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.ColoredListCellRenderer;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.JBList;
import org.jetbrains.annotations.NotNull;

import javax.swing.DefaultListModel;
import javax.swing.JPanel;
import javax.swing.ListSelectionModel;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.function.IntConsumer;

/**
 * The compiler-error list shown as the <b>JCB</b> tab of the platform Problems tool window, built from the same
 * components as the platform's own lists: a {@link JBList} in a {@link ToolbarDecorator} panel, a colored renderer
 * with a Java file icon, empty-state text, and a refresh action in the toolbar.
 *
 * <p>Updates are driven by {@code diagnosticsRevision()} every half second, so no manual refresh is needed; the
 * toolbar button exists because every tool window list has one. The tab title carries the current count.</p>
 */
final class JcodeBuddyErrorsPanel extends JPanel implements Disposable {

    private final Project project;
    private final IncrementalBuildService service;
    private final DefaultListModel<Diagnostic> model = new DefaultListModel<>();
    private final Timer timer;
    private IntConsumer titleUpdater = count -> { };

    JcodeBuddyErrorsPanel(Project project) {
        super(new BorderLayout());
        this.project = project;
        this.service = project.getService(IncrementalBuildService.class);

        JBList<Diagnostic> list = new JBList<>(model);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new ColoredListCellRenderer<>() {
            @Override
            protected void customizeCellRenderer(@NotNull javax.swing.JList<? extends Diagnostic> view,
                                                 Diagnostic diagnostic, int index, boolean selected,
                                                 boolean hasFocus) {
                setIcon(AllIcons.FileTypes.Java);
                append(diagnostic.file().getFileName() + ":" + diagnostic.line(),
                        SimpleTextAttributes.REGULAR_ATTRIBUTES);
                append("  " + diagnostic.message(), SimpleTextAttributes.GRAYED_ATTRIBUTES);
                setToolTipText(diagnostic.file() + ":" + diagnostic.line() + ":" + diagnostic.column());
            }
        });
        list.getEmptyText().setText("No compiler errors");
        list.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                if (event.getClickCount() == 2 && event.getButton() == MouseEvent.BUTTON1) {
                    int index = list.locationToIndex(event.getPoint());
                    if (index >= 0 && index < model.size()) {
                        open(model.get(index));
                    }
                }
            }
        });
        // No toolbar and no refresh button: the list keeps itself current from the diagnostics revision. The
        // platform scroll pane keeps the border and scrolling behaviour of the other tool windows.
        add(ScrollPaneFactory.createScrollPane(list, true), BorderLayout.CENTER);

        long[] shownRevision = {Long.MIN_VALUE};
        timer = new Timer(500, event -> {
            long revision = service.diagnosticsRevision();
            if (revision != shownRevision[0]) {
                shownRevision[0] = revision;
                reload();
            }
        });
        timer.setRepeats(true);
        timer.start();
        reload();
    }

    /** Lets the surrounding content reflect the count in its tab title. */
    void setTitleUpdater(IntConsumer titleUpdater) {
        this.titleUpdater = titleUpdater;
        titleUpdater.accept(model.size());
    }

    private void reload() {
        model.clear();
        for (Diagnostic diagnostic : service.currentDiagnostics()) {
            model.addElement(diagnostic);
        }
        titleUpdater.accept(model.size());
    }

    private void open(Diagnostic diagnostic) {
        VirtualFile file = LocalFileSystem.getInstance().findFileByNioFile(diagnostic.file());
        if (file == null) {
            return;
        }
        new OpenFileDescriptor(project, file, Math.max(0, diagnostic.line() - 1),
                Math.max(0, diagnostic.column() - 1)).navigate(true);
    }

    @Override
    public void dispose() {
        timer.stop();
    }
}
