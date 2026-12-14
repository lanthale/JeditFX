package at.itarchitects.jeditfx;

import at.itarchitects.jeditfx.doc.DocumentEncoding;
import at.itarchitects.jeditfx.doc.DocumentSaver;
import at.itarchitects.jeditfx.doc.DocumentSnapshot;
import at.itarchitects.jeditfx.doc.FileBackedContent;
import at.itarchitects.jeditfx.doc.LargeFileModel;
import at.itarchitects.jeditfx.doc.LineIndex;
import at.itarchitects.jeditfx.doc.OriginalFile;
import at.itarchitects.jeditfx.search.SearchEngine;
import at.itarchitects.jeditfx.syntax.HighlightingDecorator;
import at.itarchitects.jeditfx.syntax.Language;
import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.ResourceBundle;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.event.ActionEvent;
import javafx.fxml.FXML;
import javafx.fxml.Initializable;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.scene.control.Toggle;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.DragEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.AnchorPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.Duration;
import jfx.incubator.scene.control.richtext.CodeArea;
import jfx.incubator.scene.control.richtext.RichTextArea;
import jfx.incubator.scene.control.richtext.SelectionSegment;
import jfx.incubator.scene.control.richtext.TextPos;
import org.kordamp.ikonli.javafx.FontIcon;

/**
 * Main window controller. Every tab holds its own {@link Doc}: file, model,
 * background tasks, syntax and search state.
 */
public class JEditFXController implements Initializable {

    private static final Logger LOG = Logger.getLogger(JEditFXController.class.getName());

    private final FileChooser fileChooser = new FileChooser();
    private UtilityTools util;
    private int fontSize = 11;
    private int unnamedCounter;

    @FXML
    private Label sizeLabel;
    @FXML
    private Label linesLabel;
    @FXML
    private AnchorPane pane;
    @FXML
    private Button openButton;
    @FXML
    private Button closeButton;
    @FXML
    private Button saveButton;
    @FXML
    private VBox vbox;
    @FXML
    private StackPane progressInfo;
    @FXML
    private ProgressBar progressBar;
    @FXML
    private Label progressLabel;
    @FXML
    private TabPane tabbedPane;
    @FXML
    private Label charsetLabel;
    @FXML
    private MenuBar menuBar;
    @FXML
    private Menu syntaxMenu;
    @FXML
    private Menu recentMenu;
    @FXML
    private CheckBox wrapTextCheckBox;
    @FXML
    private TextField searchField;
    @FXML
    private CheckBox expertSearch;
    @FXML
    private Label searchQuantityLabel;
    @FXML
    private VBox vboxSearchOptions;
    @FXML
    private MenuItem undoMenuItem;
    @FXML
    private MenuItem redoMenuItem;
    @FXML
    private CheckBox replaceToggle;
    @FXML
    private HBox replaceBox;
    @FXML
    private TextField replaceField;

    private Stage stage;
    private ExecutorService executor;
    private final ToggleGroup syntaxGroup = new ToggleGroup();
    private RadioMenuItem autoSyntaxItem;
    private boolean updatingSyntaxMenu;

    // ================================================================ document
    /** State of one tab. */
    private final class Doc {

        final Tab tab = new Tab();
        final StackPane view = new StackPane();
        final String unnamedName;
        CodeArea textarea;
        LargeFileModel model;
        File file;
        DocumentEncoding encoding = new DocumentEncoding(StandardCharsets.UTF_8, 0);
        OriginalFile original;
        long savedModCount;
        /**
         * Result of "Replace All" that has not been saved yet: the document
         * reads this temporary file instead of {@link #file}.
         */
        Path workingCopy;
        int generation;
        int pendingCaretLine = -1;
        Task<?> indexTask;
        Task<?> saveTask;
        // syntax
        Language languageOverride; // null = auto detect
        HighlightingDecorator decorator = new HighlightingDecorator(Language.PLAIN, null);
        // search
        Task<SearchEngine.Result> searchTask;
        SearchEngine.Result searchResult;
        long searchModCount = -1;
        boolean searchIncomplete;
        String searchCountText;
        final PauseTransition researchDelay = new PauseTransition(Duration.millis(700));
        // status bar
        String linesText = "Lines: 1";
        // tab icons: grey file = saved, orange dot = modified
        final FontIcon savedIcon = new FontIcon("fa-file-text-o:12");
        final FontIcon modifiedIcon = new FontIcon("fa-circle:10");
        // lock = read-only (file has more lines than the editor can address)
        final FontIcon readOnlyIcon = new FontIcon("fa-lock:13");
        boolean shownReadOnly;
        boolean shownDirty;
        String shownName;
        String sizeText = "Size: ";

        Doc() {
            unnamedName = "Unnamed-" + (++unnamedCounter);
            savedIcon.setIconColor(Color.web("#8a8a8a"));
            modifiedIcon.setIconColor(Color.web("#e8890c"));
            readOnlyIcon.setIconColor(Color.web("#b0413e"));
            tab.setContent(view);
            tab.setUserData(this);
            tab.setOnCloseRequest(e -> {
                e.consume();
                closeDoc(this);
            });
            researchDelay.setOnFinished(e -> runSearch(this, false));
        }

        String name() {
            return file == null ? unnamedName : file.getName();
        }

        boolean isDirty() {
            if (workingCopy != null) {
                return true;
            }
            // edits that were all undone again leave the document unmodified
            return model != null && model.content().modCount() != savedModCount
                    && !model.content().isUnmodified();
        }

        /** Unnamed, unmodified and empty: may be replaced by an opened file. */
        boolean isPristine() {
            return file == null && !isDirty() && model != null && model.size() == 1
                    && model.getPlainText(0).isEmpty();
        }

        boolean isBusy() {
            return running(indexTask) || running(searchTask) || running(saveTask);
        }
    }

    private static boolean running(Task<?> t) {
        // check the state only: inside a state listener isRunning() is still
        // true although the state already is SUCCEEDED/FAILED/CANCELLED
        if (t == null) {
            return false;
        }
        return switch (t.getState()) {
            case READY, SCHEDULED, RUNNING -> true;
            default -> false;
        };
    }

    private Doc current() {
        Tab t = tabbedPane.getSelectionModel().getSelectedItem();
        return t == null ? null : (Doc) t.getUserData();
    }

    private List<Doc> docs() {
        List<Doc> out = new ArrayList<>();
        for (Tab t : tabbedPane.getTabs()) {
            if (t.getUserData() instanceof Doc d) {
                out.add(d);
            }
        }
        return out;
    }

    // ================================================================== setup
    @Override
    public void initialize(URL url, ResourceBundle rb) {
        executor = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "jeditfx-worker");
            t.setDaemon(true);
            return t;
        });
        menuBar.useSystemMenuBarProperty().set(true);
        util = new UtilityTools();
        searchQuantityLabel.setVisible(false);
        vboxSearchOptions.setAlignment(Pos.CENTER);
        vboxSearchOptions.getChildren().remove(searchQuantityLabel);
        replaceBox.visibleProperty().bind(replaceToggle.selectedProperty());
        replaceBox.managedProperty().bind(replaceToggle.selectedProperty());
        replaceToggle.selectedProperty().addListener((obs, o, n) -> {
            if (n) {
                replaceField.requestFocus();
            }
        });
        Tooltip escapes = new Tooltip("""
                \\n = LF, \\r = CR, \\t = Tab, \\\\ = backslash
                e.g. \\r\\n -> \\n converts CR/LF to LF
                Expert: regular expression, \\R = any line break, $1 = group 1""");
        searchField.setTooltip(escapes);
        replaceField.setTooltip(escapes);
        fileChooser.setInitialDirectory(new File(System.getProperty("user.home")));
        fileChooser.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("All Files", "*.*"),
                new FileChooser.ExtensionFilter("Text Files", "*.txt"));
        progressInfo.setVisible(false);
        tabbedPane.getTabs().clear();
        tabbedPane.setTabClosingPolicy(TabPane.TabClosingPolicy.ALL_TABS);
        tabbedPane.getSelectionModel().selectedItemProperty().addListener((obs, o, n) -> onTabSelected());
        buildSyntaxMenu();
        loadRecentFiles();
        rebuildRecentMenu();
        installDragAndDrop();
        newDocument();
    }

    public void init(Stage myStage) {
        this.stage = myStage;
    }

    private void buildSyntaxMenu() {
        if (syntaxMenu == null) {
            return;
        }
        autoSyntaxItem = new RadioMenuItem("Auto detect");
        autoSyntaxItem.setToggleGroup(syntaxGroup);
        autoSyntaxItem.setSelected(true);
        autoSyntaxItem.setOnAction(e -> setLanguage(null));
        syntaxMenu.getItems().addAll(autoSyntaxItem, new SeparatorMenuItem());
        for (Language l : Language.values()) {
            RadioMenuItem mi = new RadioMenuItem(l.displayName());
            mi.setToggleGroup(syntaxGroup);
            mi.setUserData(l);
            mi.setOnAction(e -> setLanguage(l));
            syntaxMenu.getItems().add(mi);
        }
    }

    private void installDragAndDrop() {
        // filters: the editor control itself would otherwise handle file drops
        tabbedPane.addEventFilter(DragEvent.DRAG_OVER, event -> {
            if (event.getDragboard().hasFiles()) {
                event.acceptTransferModes(TransferMode.COPY_OR_MOVE);
                event.consume();
            }
        });
        tabbedPane.addEventFilter(DragEvent.DRAG_DROPPED, event -> {
            if (event.getDragboard().hasFiles()) {
                List<File> files = new ArrayList<>(event.getDragboard().getFiles());
                event.setDropCompleted(true);
                event.consume();
                Platform.runLater(() -> openFiles(files));
            }
        });
    }

    private void installEditor(Doc d, LargeFileModel m) {
        if (d.textarea != null) {
            d.textarea.wrapTextProperty().unbind();
        }
        CodeArea area = new CodeArea(m);
        area.setLeftDecorator(new PhysicalLineNumberDecorator(m, area.fontProperty()));
        area.setHighlightCurrentParagraph(true);
        area.wrapTextProperty().bind(wrapTextCheckBox.selectedProperty());
        area.setFont(Font.font("Monospaced", fontSize));
        area.setSyntaxDecorator(d.decorator);
        area.addEventFilter(KeyEvent.KEY_PRESSED, this::handleEditorKeys);
        // the editor's own undo/redo keys and the menu use the same code
        area.getInputMap().registerFunction(RichTextArea.Tag.UNDO, () -> undo(d));
        area.getInputMap().registerFunction(RichTextArea.Tag.REDO, () -> redo(d));
        m.addListener(ch -> onContentChanged(d));
        d.model = m;
        d.textarea = area;
        d.view.getChildren().setAll(area);
        if (d == current()) {
            bindUndoMenu(d);
            Platform.runLater(area::requestFocus);
        }
    }

    private void handleEditorKeys(KeyEvent e) {
        if (e.getCode() == KeyCode.F3) {
            if (e.isShiftDown()) {
                findPrevious();
            } else {
                findNext();
            }
            e.consume();
        } else if (e.getCode() == KeyCode.F && e.isShortcutDown()) {
            focusSearch();
            e.consume();
        }
    }

    // ============================================================ tab handling
    private void onTabSelected() {
        Doc d = current();
        if (d == null) {
            return;
        }
        refreshStatus(d);
        updateProgressDisplay();
        showSearchCount(d.searchCountText);
        bindUndoMenu(d);
        updatingSyntaxMenu = true;
        try {
            Toggle sel = autoSyntaxItem;
            if (d.languageOverride != null) {
                for (Toggle t : syntaxGroup.getToggles()) {
                    if (t.getUserData() == d.languageOverride) {
                        sel = t;
                    }
                }
            }
            if (sel != null) {
                syntaxGroup.selectToggle(sel);
            }
        } finally {
            updatingSyntaxMenu = false;
        }
        if (d.textarea != null) {
            Platform.runLater(d.textarea::requestFocus);
        }
    }

    private void refreshStatus(Doc d) {
        if (d != current()) {
            return;
        }
        linesLabel.setText(d.linesText);
        sizeLabel.setText(d.sizeText);
        charsetLabel.setText(d.encoding == null ? "" : d.encoding.displayName());
    }

    private void updateTitle(Doc d) {
        String name = d.name();
        boolean dirty = d.isDirty();
        boolean readOnly = isReadOnly(d);
        d.tab.setText(name);
        // only touch the graphic/tooltip when something changed (called on every edit)
        if (d.tab.getGraphic() == null || d.shownDirty != dirty || d.shownReadOnly != readOnly
                || !name.equals(d.shownName)) {
            d.shownDirty = dirty;
            d.shownReadOnly = readOnly;
            d.shownName = name;
            String path = d.file == null ? name : d.file.getAbsolutePath();
            if (readOnly) {
                d.tab.setGraphic(d.readOnlyIcon);
                d.tab.setTooltip(new Tooltip(path + "\n(read-only – too many lines, only the first "
                        + String.format("%,d", d.model.size()) + " rows are shown)"));
            } else {
                d.tab.setGraphic(dirty ? d.modifiedIcon : d.savedIcon);
                d.tab.setTooltip(new Tooltip(dirty ? path + "\n(modified – not saved)" : path));
            }
        }
    }

    /** Shows the progress of the current tab's running task, if any. */
    private void updateProgressDisplay() {
        Doc d = current();
        Task<?> t = null;
        if (d != null) {
            if (running(d.saveTask)) {
                t = d.saveTask;
            } else if (running(d.searchTask)) {
                t = d.searchTask;
            } else if (running(d.indexTask)) {
                t = d.indexTask;
            }
        }
        progressBar.progressProperty().unbind();
        progressLabel.textProperty().unbind();
        if (t == null) {
            progressInfo.setVisible(false);
        } else {
            progressBar.progressProperty().bind(t.progressProperty());
            progressLabel.textProperty().bind(t.messageProperty());
            progressBar.setVisible(true);
            progressLabel.setVisible(true);
            progressInfo.setVisible(true);
        }
    }

    /** Submits a task of a document and keeps the progress display in sync. */
    private void submit(Task<?> task) {
        task.stateProperty().addListener((obs, o, n) -> {
            switch (n) {
                case SUCCEEDED, FAILED, CANCELLED -> updateProgressDisplay();
                default -> {
                }
            }
        });
        executor.submit(task);
        updateProgressDisplay();
    }

    // =============================================================== documents
    /** Creates a new, empty document in a new tab. */
    private Doc newDocument() {
        Doc d = new Doc();
        installEditor(d, new LargeFileModel(new FileBackedContent()));
        d.savedModCount = d.model.content().modCount();
        updateDecorator(d);
        updateTitle(d);
        tabbedPane.getTabs().add(d.tab);
        tabbedPane.getSelectionModel().select(d.tab);
        return d;
    }

    /** Cancels background work of a document and releases its file. */
    private void release(Doc d) {
        d.generation++;
        cancel(d.indexTask);
        cancel(d.searchTask);
        cancel(d.saveTask);
        d.indexTask = null;
        d.searchTask = null;
        d.researchDelay.stop();
        d.searchResult = null;
        d.searchIncomplete = false;
        d.searchCountText = null;
        d.decorator = d.decorator.withSearch(null);
        d.pendingCaretLine = -1;
        if (d.original != null) {
            closeQuietly(d.original);
            d.original = null;
        }
        if (d == current()) {
            showSearchCount(null);
            updateProgressDisplay();
        }
    }

    private static void cancel(Task<?> t) {
        if (t != null && !t.isDone()) {
            t.cancel();
        }
    }

    private static void closeQuietly(OriginalFile f) {
        try {
            f.close();
        } catch (IOException ex) {
            LOG.log(Level.FINE, "Closing file", ex);
        }
    }

    /** Closes a tab, asking to save unsaved changes first. */
    private void closeDoc(Doc d) {
        runAfterConfirm(d, () -> {
            release(d);
            discardWorkingCopy(d);
            tabbedPane.getTabs().remove(d.tab);
            if (tabbedPane.getTabs().isEmpty()) {
                newDocument();
            }
        });
    }

    /**
     * Opens files, each in its own tab. Files that are already open are
     * selected; an empty unnamed tab is reused.
     */
    public void openFiles(List<File> files) {
        for (File f : files) {
            if (f != null && f.isFile()) {
                openFile(f);
            }
        }
    }

    /** Opens the file in a new tab (or selects the tab showing it). */
    public void openFile(File f) {
        if (f == null) {
            return;
        }
        File abs = f.getAbsoluteFile();
        for (Doc d : docs()) {
            if (d.file != null && d.file.getAbsoluteFile().equals(abs)) {
                tabbedPane.getSelectionModel().select(d.tab);
                return;
            }
        }
        Doc d = current();
        if (d == null || !d.isPristine() || d.isBusy()) {
            d = newDocument();
        }
        loadFile(d, abs, -1);
        tabbedPane.getSelectionModel().select(d.tab);
    }

    /** Loads the file into the document (any previous content is dropped). */
    private void loadFile(Doc d, File f, int caretLine) {
        loadFile(d, f, f.toPath(), null, caretLine);
    }

    /**
     * Loads the document from source, which is either the file itself or a
     * working copy of it (the result of "Replace All").
     *
     * @param f the file of the document (may be null for a working copy)
     * @param knownEncoding encoding of source, null to detect it
     */
    private void loadFile(Doc d, File f, Path source, DocumentEncoding knownEncoding, int caretLine) {
        Path oldCopy = d.workingCopy;
        release(d);
        d.workingCopy = f != null && source.equals(f.toPath()) ? null : source;
        if (oldCopy != null && !oldCopy.equals(d.workingCopy)) {
            deleteQuietly(oldCopy);
        }
        final int gen = d.generation;
        d.file = f;
        d.pendingCaretLine = caretLine;
        if (f != null) {
            fileChooser.setInitialDirectory(f.getParentFile());
            addRecentFile(f);
        }
        d.linesText = "Lines: …";
        d.sizeText = "Size: " + formatSize(source.toFile().length());
        // empty placeholder until the first lines are indexed
        installEditor(d, new LargeFileModel(new FileBackedContent()));
        d.textarea.setEditable(false);
        d.savedModCount = d.model.content().modCount();
        updateDecorator(d);
        updateTitle(d);
        refreshStatus(d);

        final AtomicReference<LineIndex.Snapshot> pending = new AtomicReference<>();
        Task<Void> task = new Task<>() {
            private long lastUi;

            @Override
            protected Void call() throws Exception {
                updateMessage("Detecting encoding…");
                Path path = source;
                DocumentEncoding enc = knownEncoding != null ? knownEncoding : DocumentEncoding.detect(path);
                OriginalFile orig = new OriginalFile(path, enc);
                Platform.runLater(() -> {
                    if (gen == d.generation) {
                        d.encoding = enc;
                        d.original = orig;
                        refreshStatus(d);
                    } else {
                        closeQuietly(orig);
                    }
                });
                LineIndex index = new LineIndex(path, enc);
                updateMessage("Indexing…");
                index.build((snap, done, total) -> {
                    updateProgress(done, Math.max(total, 1));
                    long now = System.nanoTime();
                    if (snap.done() || now - lastUi > 150_000_000L) {
                        lastUi = now;
                        if (pending.getAndSet(snap) == null) {
                            Platform.runLater(() -> {
                                LineIndex.Snapshot s = pending.getAndSet(null);
                                if (s != null && gen == d.generation) {
                                    applyIndex(d, s, orig);
                                }
                            });
                        }
                    }
                }, this::isCancelled);
                return null;
            }
        };
        task.setOnFailed(e -> {
            if (gen == d.generation) {
                Throwable ex = task.getException();
                util.showError("Error reading file " + source.toAbsolutePath(),
                        ex instanceof Exception x ? x : new Exception(ex));
            }
        });
        d.indexTask = task;
        submit(task);
    }

    /** Applies index progress on the FX thread. */
    /** True if the document only shows the first part of a file with too many lines. */
    private static boolean isReadOnly(Doc d) {
        return d.model != null && d.model.content().isTruncated();
    }

    private void applyIndex(Doc d, LineIndex.Snapshot s, OriginalFile orig) {
        FileBackedContent content = d.model.content();
        if (content.original() == null) {
            if (s.lineCount() == 0) {
                return;
            }
            // first visible lines: replace the placeholder by the file backed model
            installEditor(d, new LargeFileModel(new FileBackedContent(orig, s)));
            d.savedModCount = d.model.content().modCount();
            d.textarea.setEditable(false);
        } else {
            d.model.applyIndex(s);
        }
        d.linesText = linesText(d) + (s.done() ? "" : " …");
        if (d.pendingCaretLine >= 0 && d.pendingCaretLine < d.model.size()) {
            d.textarea.select(TextPos.ofLeading(d.pendingCaretLine, 0));
            d.pendingCaretLine = -1;
        }
        if (s.finished()) {
            d.textarea.setEditable(true);
            d.sizeText = "Size: " + formatSize(s.fileSize());
            updateTitle(d);
            if (d.searchIncomplete) {
                runSearch(d, false);
            }
        } else if (s.truncated()) {
            enterReadOnly(d, s);
        }
        refreshStatus(d);
    }

    /** Status bar text: physical lines, plus display lines if long lines are split. */
    private static String linesText(Doc d) {
        FileBackedContent content = d.model.content();
        int physical = content.physicalLineCount();
        if (content.isIndexing() && content.size() > 0 && content.isContinued(content.size() - 1)) {
            physical++; // the long line that is still being read
        }
        int display = d.model.size();
        if (content.isTruncated()) {
            // physical lines of the shown part; the file has more
            return "Lines: > " + String.format("%,d", physical) + " (read-only, first "
                    + String.format("%,d", display) + " rows shown)";
        }
        String text = "Lines: " + String.format("%,d", physical);
        if (display != physical) {
            text += " (" + String.format("%,d", display) + " rows)";
        }
        return text;
    }

    private void onContentChanged(Doc d) {
        updateTitle(d);
        if (!d.model.content().isIndexing()) {
            String lines = linesText(d);
            if (!lines.equals(d.linesText)) {
                d.linesText = lines;
                refreshStatus(d);
            }
        }
        if (d.searchResult != null && d.model.content().modCount() != d.searchModCount
                && !d.model.content().isIndexing()) {
            d.researchDelay.playFromStart();
        }
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        String[] units = {"KB", "MB", "GB", "TB", "PB"};
        double v = bytes;
        int u = -1;
        while (v >= 1024 && u < units.length - 1) {
            v /= 1024;
            u++;
        }
        return String.format("%,.1f %s", v, units[u]);
    }

    /**
     * Runs the action; if the document has unsaved changes the user is asked
     * first whether to save them.
     */
    private void runAfterConfirm(Doc d, Runnable action) {
        if (d == null || !d.isDirty()) {
            action.run();
            return;
        }
        tabbedPane.getSelectionModel().select(d.tab);
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                "Save changes to " + d.name() + "?",
                ButtonType.YES, ButtonType.NO, ButtonType.CANCEL);
        alert.setTitle("Unsaved changes");
        alert.setHeaderText(null);
        alert.showAndWait();
        if (alert.getResult() == ButtonType.YES) {
            saveDocument(d, false, action);
        } else if (alert.getResult() == ButtonType.NO) {
            action.run();
        }
    }

    /** Asks for every modified document in turn, then runs the action. */
    private void runAfterConfirmAll(List<Doc> remaining, Runnable action) {
        if (remaining.isEmpty()) {
            action.run();
            return;
        }
        Doc d = remaining.get(0);
        List<Doc> rest = remaining.subList(1, remaining.size());
        runAfterConfirm(d, () -> runAfterConfirmAll(rest, action));
    }

    // ================================================================= actions
    @FXML
    public void exit() {
        runAfterConfirmAll(docs(), () -> {
            for (Doc d : docs()) {
                release(d);
                discardWorkingCopy(d);
            }
            Window w = window();
            if (w instanceof Stage s) {
                App.saveSettings(s, this);
            }
            executor.shutdownNow();
            Platform.exit();
            System.exit(0);
        });
    }

    // ============================================================ recent files
    private static final int MAX_RECENT = 5;
    private final List<File> recentFiles = new ArrayList<>();

    private static Path recentFilesStore() {
        return Path.of(System.getProperty("user.home"), ".jeditfx", "recent-files.txt");
    }

    private void loadRecentFiles() {
        recentFiles.clear();
        Path store = recentFilesStore();
        if (!Files.isRegularFile(store)) {
            return;
        }
        try {
            for (String line : Files.readAllLines(store, StandardCharsets.UTF_8)) {
                if (!line.isBlank() && recentFiles.size() < MAX_RECENT) {
                    recentFiles.add(new File(line.strip()));
                }
            }
        } catch (IOException ex) {
            Logger.getLogger(JEditFXController.class.getName()).log(Level.FINE, "cannot read recent files", ex);
        }
    }

    private void saveRecentFiles() {
        Path store = recentFilesStore();
        try {
            Files.createDirectories(store.getParent());
            List<String> lines = new ArrayList<>();
            for (File f : recentFiles) {
                lines.add(f.getAbsolutePath());
            }
            Files.write(store, lines, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            Logger.getLogger(JEditFXController.class.getName()).log(Level.FINE, "cannot write recent files", ex);
        }
    }

    /** Moves the file to the top of the recent list (max. 5 entries). */
    private void addRecentFile(File f) {
        File abs = f.getAbsoluteFile();
        LinkedHashSet<File> set = new LinkedHashSet<>();
        set.add(abs);
        set.addAll(recentFiles);
        recentFiles.clear();
        for (File r : set) {
            if (recentFiles.size() == MAX_RECENT) {
                break;
            }
            recentFiles.add(r);
        }
        saveRecentFiles();
        rebuildRecentMenu();
    }

    private void rebuildRecentMenu() {
        if (recentMenu == null) {
            return;
        }
        recentMenu.getItems().clear();
        if (recentFiles.isEmpty()) {
            MenuItem none = new MenuItem("No Recent Files");
            none.setDisable(true);
            recentMenu.getItems().add(none);
            return;
        }
        for (File f : recentFiles) {
            MenuItem item = new MenuItem(f.getName() + "  —  " + f.getParent());
            item.setMnemonicParsing(false);
            item.setOnAction(e -> {
                if (f.isFile()) {
                    openFile(f);
                } else {
                    recentFiles.remove(f);
                    saveRecentFiles();
                    rebuildRecentMenu();
                    Alert alert = new Alert(Alert.AlertType.WARNING, "File not found:\n" + f.getAbsolutePath());
                    alert.initOwner(window());
                    alert.showAndWait();
                }
            });
            recentMenu.getItems().add(item);
        }
        recentMenu.getItems().add(new SeparatorMenuItem());
        MenuItem clear = new MenuItem("Clear Recent Files");
        clear.setOnAction(e -> {
            recentFiles.clear();
            saveRecentFiles();
            rebuildRecentMenu();
        });
        recentMenu.getItems().add(clear);
    }

    @FXML
    public void openFileAction(ActionEvent event) {
        fileChooser.setTitle("Open File");
        List<File> files = fileChooser.showOpenMultipleDialog(window());
        if (files != null) {
            openFiles(files);
        }
    }

    @FXML
    private void newFileAction(ActionEvent event) {
        newDocument();
    }

    @FXML
    private void closeFileAction(ActionEvent event) {
        Doc d = current();
        if (d != null) {
            closeDoc(d);
        }
    }

    @FXML
    private void saveFileAction(ActionEvent event) {
        Doc d = current();
        if (d != null) {
            saveDocument(d, false, null);
        }
    }

    @FXML
    private void saveAsFileAction(ActionEvent event) {
        Doc d = current();
        if (d != null) {
            saveDocument(d, true, null);
        }
    }

    private Window window() {
        if (stage != null) {
            return stage;
        }
        return tabbedPane.getScene() == null ? null : tabbedPane.getScene().getWindow();
    }

    /**
     * Saves the document in the background; the file is reloaded afterwards.
     */
    /**
     * The file has more lines than the editor can address: keep the first
     * part visible and searchable, but read-only.
     */
    private void enterReadOnly(Doc d, LineIndex.Snapshot s) {
        d.textarea.setEditable(false);
        long shownBytes = s.tailStart();
        long total = d.file == null ? shownBytes : d.file.length();
        d.sizeText = "Size: " + formatSize(total) + " (" + formatSize(shownBytes) + " shown)";
        updateTitle(d);
        if (d.searchIncomplete) {
            runSearch(d, false);
        }
        Alert info = new Alert(Alert.AlertType.INFORMATION);
        info.setTitle("File opened read-only");
        info.setHeaderText(d.name() + " has too many lines");
        info.setContentText("The editor can display at most " + String.format("%,d", d.model.size())
                + " rows. Only the first " + String.format("%,d", d.model.size()) + " rows ("
                + formatSize(shownBytes) + " of " + formatSize(total) + ") are shown.\n\n"
                + "You can scroll, search and copy in this part. Editing and saving are disabled "
                + "so that the rest of the file cannot be lost.");
        info.initOwner(window());
        info.show(); // not modal: the file stays usable
    }

    private void saveDocument(Doc d, boolean saveAs, Runnable after) {
        if (isReadOnly(d)) {
            new Alert(Alert.AlertType.INFORMATION, d.name() + " is opened read-only because it has more lines "
                    + "than the editor can display. Saving would lose the rest of the file.").showAndWait();
            return;
        }
        if (d.model.content().isIndexing()) {
            new Alert(Alert.AlertType.INFORMATION, "Please wait until the file is completely loaded.").showAndWait();
            return;
        }
        if (running(d.saveTask)) {
            return;
        }
        File target = d.file;
        if (target == null || saveAs) {
            fileChooser.setTitle("Save As");
            fileChooser.setInitialFileName(d.name());
            target = fileChooser.showSaveDialog(window());
            if (target == null) {
                return;
            }
        }
        final File dest = target.getAbsoluteFile();
        final DocumentSnapshot snap = d.model.content().snapshot();
        final DocumentEncoding enc = d.encoding;
        final LineIndex.Terminator sep = snap.separator();
        final int caretLine = d.textarea.getCaretPosition() == null ? 0 : d.textarea.getCaretPosition().index();
        if (d.workingCopy != null && d.model.content().modCount() == d.savedModCount
                && sameDirectory(d.workingCopy, dest.toPath())) {
            // unchanged result of "Replace All": move the working copy over
            // the file instead of writing the whole document again
            Path copy = d.workingCopy;
            release(d);
            try {
                DocumentSaver.commit(copy, dest.toPath());
                d.workingCopy = null; // moved, nothing left to delete
                loadFile(d, dest, caretLine);
                if (after != null) {
                    after.run();
                }
            } catch (IOException ex) {
                util.showError("Error writing file " + dest.getAbsolutePath(), ex);
                loadFile(d, d.file, copy, enc, caretLine);
            }
            return;
        }
        final int gen = d.generation;
        d.textarea.setEditable(false);

        Task<Path> task = new Task<>() {
            @Override
            protected Path call() throws Exception {
                updateMessage("Saving…");
                return DocumentSaver.writeTemp(snap, dest.toPath(), enc, sep,
                        (done, total) -> updateProgress(done, total), this::isCancelled);
            }
        };
        task.setOnSucceeded(e -> {
            Path tmp = task.getValue();
            if (tmp == null || gen != d.generation) {
                return;
            }
            File previous = d.file;
            Path copy = d.workingCopy;
            try {
                // the original file must be closed before it can be replaced (Windows)
                release(d);
                DocumentSaver.commit(tmp, dest.toPath());
                loadFile(d, dest, caretLine);
                if (after != null) {
                    after.run();
                }
            } catch (IOException ex) {
                util.showError("Error writing file " + dest.getAbsolutePath(), ex);
                if (copy != null) {
                    loadFile(d, previous, copy, enc, caretLine);
                } else if (previous != null) {
                    loadFile(d, previous, caretLine);
                }
            }
        });
        task.setOnFailed(e -> {
            if (d.textarea != null) {
                d.textarea.setEditable(true);
            }
            Throwable ex = task.getException();
            util.showError("Error writing file " + dest.getAbsolutePath(),
                    ex instanceof Exception x ? x : new Exception(ex));
        });
        d.saveTask = task;
        submit(task);
    }

    @FXML
    private void FontIncreaseAction(ActionEvent event) {
        setFontSize(fontSize + 1);
    }

    @FXML
    private void FontDecreaseAction(ActionEvent event) {
        setFontSize(Math.max(6, fontSize - 1));
    }

    private CodeArea area() {
        Doc d = current();
        return d == null ? null : d.textarea;
    }

    @FXML
    private void undoAction(ActionEvent event) {
        if (!textFieldFocused()) {
            undo(current());
        }
    }

    @FXML
    private void redoAction(ActionEvent event) {
        if (!textFieldFocused()) {
            redo(current());
        }
    }

    /** The search/replace fields handle their own undo keys. */
    private boolean textFieldFocused() {
        return tabbedPane.getScene() != null
                && tabbedPane.getScene().getFocusOwner() instanceof javafx.scene.control.TextField;
    }

    /** Set while an undo/redo of the current key event or menu action runs. */
    private boolean undoRedoBusy;

    private void undo(Doc d) {
        undoRedo(d, true);
    }

    private void redo(Doc d) {
        undoRedo(d, false);
    }

    private void undoRedo(Doc d, boolean undo) {
        // the same key stroke may reach the editor and the menu accelerator:
        // run only once per event
        if (d == null || d.textarea == null || undoRedoBusy || !d.textarea.isEditable()) {
            return;
        }
        undoRedoBusy = true;
        Platform.runLater(() -> undoRedoBusy = false);
        // directly on the model: RichTextArea.undo() would call this method again
        // (code model: no style resolver needed)
        TextPos[] sel = undo ? d.model.undo(null) : d.model.redo(null);
        if (sel != null && sel.length == 2) {
            d.textarea.select(sel[0], sel[1]);
        }
        d.textarea.requestFocus();
    }

    /** Enables the Undo/Redo menu items according to the document. */
    private void bindUndoMenu(Doc d) {
        undoMenuItem.disableProperty().unbind();
        redoMenuItem.disableProperty().unbind();
        if (d == null || d.model == null) {
            undoMenuItem.setDisable(true);
            redoMenuItem.setDisable(true);
            return;
        }
        undoMenuItem.disableProperty().bind(d.model.undoableProperty().not());
        redoMenuItem.disableProperty().bind(d.model.redoableProperty().not());
    }

    @FXML
    private void cutAction(ActionEvent event) {
        if (area() != null) {
            area().cut();
        }
    }

    @FXML
    private void copyAction(ActionEvent event) {
        if (area() != null) {
            area().copy();
        }
    }

    @FXML
    private void pasteAction(ActionEvent event) {
        if (area() != null) {
            area().pastePlainText();
        }
    }

    @FXML
    private void deleteAction(ActionEvent event) {
        if (area() != null) {
            area().delete();
        }
    }

    @FXML
    private void selectAllAction(ActionEvent event) {
        if (area() != null) {
            area().selectAll();
        }
    }

    @FXML
    private void findAction(ActionEvent event) {
        focusSearch();
    }

    @FXML
    private void findNextAction(ActionEvent event) {
        findNext();
    }

    @FXML
    private void findPreviousAction(ActionEvent event) {
        findPrevious();
    }

    private void focusSearch() {
        searchField.requestFocus();
        searchField.selectAll();
    }

    // ================================================================= syntax
    private void setLanguage(Language l) {
        Doc d = current();
        if (updatingSyntaxMenu || d == null) {
            return;
        }
        d.languageOverride = l;
        updateDecorator(d);
    }

    private void updateDecorator(Doc d) {
        Language lang = d.languageOverride != null ? d.languageOverride : Language.detect(d.file);
        d.decorator = d.decorator.withLanguage(lang);
        if (d.textarea != null) {
            d.textarea.setSyntaxDecorator(d.decorator);
        }
    }

    private void setSearchPattern(Doc d, Pattern p) {
        d.decorator = d.decorator.withSearch(p);
        d.textarea.setSyntaxDecorator(d.decorator);
    }

    // ================================================================= search
    @FXML
    private void searchAction(KeyEvent event) {
        Doc d = current();
        if (d == null) {
            return;
        }
        if (event.getCode() == KeyCode.ENTER) {
            if (event.isShiftDown()) {
                findPrevious();
            } else if (d.searchResult != null
                    && samePattern(d.searchResult.pattern(), searchField.getText(), expertSearch.isSelected())
                    && d.model.content().modCount() == d.searchModCount) {
                findNext();
            } else {
                runSearch(d, true);
            }
            event.consume();
        } else if (event.getCode() == KeyCode.ESCAPE) {
            d.textarea.requestFocus();
        }
    }

    private static boolean samePattern(Pattern p, String text, boolean expert) {
        try {
            Pattern q = SearchEngine.compile(text, expert);
            return q.pattern().equals(p.pattern()) && q.flags() == p.flags();
        } catch (PatternSyntaxException ex) {
            return false;
        }
    }

    /**
     * Searches the whole document in the background.
     *
     * @param jump select the first match when done
     */
    private void runSearch(Doc d, boolean jump) {
        d.researchDelay.stop();
        cancel(d.searchTask);
        // a re-search after edits keeps the pattern of the last search
        Pattern pattern;
        if (!jump && d.searchResult != null) {
            pattern = d.searchResult.pattern();
        } else {
            String text = searchField.getText();
            if (text == null || text.isEmpty()) {
                d.searchResult = null;
                setSearchPattern(d, null);
                setSearchCount(d, null);
                return;
            }
            try {
                pattern = SearchEngine.compile(text, expertSearch.isSelected());
            } catch (PatternSyntaxException ex) {
                setSearchCount(d, "Invalid regex");
                return;
            }
        }
        setSearchPattern(d, pattern);
        final FileBackedContent content = d.model.content();
        final DocumentSnapshot snap = content.snapshot();
        final long modCount = content.modCount();
        final boolean incomplete = content.isIndexing();
        final int gen = d.generation;
        Task<SearchEngine.Result> task = new Task<>() {
            @Override
            protected SearchEngine.Result call() throws Exception {
                updateMessage("Finding text…");
                return SearchEngine.search(snap, pattern, (done, total, found) -> {
                    updateProgress(done, Math.max(total, 1));
                    updateMessage("Finding text… " + String.format("%,d", found) + " found");
                }, this::isCancelled);
            }
        };
        task.setOnSucceeded(e -> {
            if (gen != d.generation || task != d.searchTask) {
                return;
            }
            SearchEngine.Result r = task.getValue();
            if (r == null) {
                return;
            }
            d.searchResult = r;
            d.searchModCount = modCount;
            d.searchIncomplete = incomplete;
            setSearchCount(d, String.format("%,d found", r.matchCount()) + (incomplete ? " …" : ""));
            if (jump && r.matchingLineCount() > 0) {
                selectMatch(d, r.line(0), 0, true);
            }
        });
        task.setOnFailed(e -> {
            Throwable ex = task.getException();
            util.showError("Error while searching", ex instanceof Exception x ? x : new Exception(ex));
        });
        d.searchTask = task;
        submit(task);
    }

    private void setSearchCount(Doc d, String text) {
        d.searchCountText = text;
        if (d == current()) {
            showSearchCount(text);
        }
    }

    private void showSearchCount(String text) {
        if (text != null) {
            if (!vboxSearchOptions.getChildren().contains(searchQuantityLabel)) {
                vboxSearchOptions.getChildren().add(searchQuantityLabel);
            }
            searchQuantityLabel.setVisible(true);
            vboxSearchOptions.setAlignment(Pos.CENTER_LEFT);
            searchQuantityLabel.setText(text);
        } else {
            searchQuantityLabel.setVisible(false);
            vboxSearchOptions.getChildren().remove(searchQuantityLabel);
            vboxSearchOptions.setAlignment(Pos.CENTER);
        }
    }

    @FXML
    private void ScrollNextAction(ActionEvent event) {
        findNext();
    }

    @FXML
    private void ScrollPrevAction(ActionEvent event) {
        findPrevious();
    }

    private void findNext() {
        Doc d = current();
        if (d == null) {
            return;
        }
        SearchEngine.Result r = d.searchResult;
        if (r == null) {
            runSearch(d, true);
            return;
        }
        SelectionSegment sel = d.textarea.getSelection();
        TextPos from = sel == null ? TextPos.ZERO : sel.getMax();
        int line = from.index();
        if (selectMatch(d, line, from.offset(), true)) {
            return;
        }
        // following lines with matches (re-checked: the text may have changed)
        int n = r.nextLine(line);
        int guard = 0;
        while (n >= 0 && guard++ < 10_000) {
            if (selectMatch(d, n, 0, true)) {
                return;
            }
            n = r.nextLine(n);
        }
        // wrap around
        if (r.matchingLineCount() > 0 && r.line(0) <= line) {
            selectMatch(d, r.line(0), 0, true);
        }
    }

    private void findPrevious() {
        Doc d = current();
        if (d == null) {
            return;
        }
        SearchEngine.Result r = d.searchResult;
        if (r == null) {
            runSearch(d, true);
            return;
        }
        SelectionSegment sel = d.textarea.getSelection();
        TextPos from = sel == null ? TextPos.ZERO : sel.getMin();
        int line = from.index();
        if (selectMatch(d, line, from.offset(), false)) {
            return;
        }
        int n = r.previousLine(line);
        int guard = 0;
        while (n >= 0 && guard++ < 10_000) {
            if (selectMatch(d, n, Integer.MAX_VALUE, false)) {
                return;
            }
            n = r.previousLine(n);
        }
        int count = r.matchingLineCount();
        if (count > 0 && r.line(count - 1) >= line) {
            selectMatch(d, r.line(count - 1), Integer.MAX_VALUE, false);
        }
    }

    /** A match in the editor. */
    private record Found(TextPos start, TextPos end, MatchResult match) {

    }

    /** Matches longer than this (in characters) cannot be selected. */
    private static final int SELECT_LIMIT = 1024 * 1024;

    /**
     * Selects a match in the given line.
     *
     * @param forward true: first match starting at or after offset; false:
     * last match starting before offset
     */
    private boolean selectMatch(Doc d, int line, int offset, boolean forward) {
        Found f = findMatch(d, d.searchResult.pattern(), line, offset, forward);
        if (f == null) {
            return false;
        }
        d.textarea.select(f.start(), f.end());
        return true;
    }

    /**
     * Finds a (non empty) match that starts in the given line. The line is
     * joined with its terminator and, as long as the pattern needs more text,
     * with the following lines, so that matches across line breaks are found
     * like by the search.
     *
     * @param forward true: first match starting at or after offset; false:
     * last match starting before offset (Integer.MAX_VALUE: before the end of
     * the line including its terminator)
     */
    private static Found findMatch(Doc d, Pattern pattern, int line, int offset, boolean forward) {
        FileBackedContent c = d.model.content();
        if (line < 0 || line >= c.size()) {
            return null;
        }
        String text = c.getText(line);
        int len = text.length();
        int lineEnd = len + c.terminator(line).length();
        StringBuilder sb = new StringBuilder(lineEnd + 64).append(text).append(c.terminator(line));
        List<int[]> rows = new ArrayList<>(); // {offset in sb, text length}
        rows.add(new int[]{0, len});
        int last = line;
        int searchFrom = forward || offset != Integer.MAX_VALUE
                ? Math.min(Math.max(offset, 0), len) : lineEnd;
        while (true) {
            Matcher m = pattern.matcher(sb);
            MatchResult found = null;
            if (forward) {
                if (m.find(searchFrom)) {
                    do {
                        if (m.start() >= lineEnd) {
                            break; // starts in the next line: found there
                        }
                        if (m.end() > m.start()) {
                            found = m.toMatchResult();
                            break;
                        }
                    } while (m.find());
                }
            } else {
                while (m.find()) {
                    if (m.start() >= searchFrom || m.start() >= lineEnd) {
                        break;
                    }
                    if (m.end() > m.start()) {
                        found = m.toMatchResult();
                    }
                }
            }
            if (m.hitEnd() && last + 1 < c.size() && sb.length() < SELECT_LIMIT) {
                // the result may change with more text: double the joined text
                int target = sb.length() * 2 + 256;
                while (sb.length() < target && last + 1 < c.size()) {
                    last++;
                    String t = c.getText(last);
                    rows.add(new int[]{sb.length(), t.length()});
                    sb.append(t).append(c.terminator(last));
                }
                continue;
            }
            if (found == null) {
                return null;
            }
            return new Found(position(c, line, rows, found.start()), position(c, line, rows, found.end()), found);
        }
    }

    /** Editor position of an offset in the joined text of findMatch. */
    private static TextPos position(FileBackedContent c, int line, List<int[]> rows, int p) {
        int i = rows.size() - 1;
        while (i > 0 && rows.get(i)[0] > p) {
            i--;
        }
        int off = p - rows.get(i)[0];
        int index = line + i;
        if (off > rows.get(i)[1]) {
            // inside a line terminator: behind the line break
            return index + 1 < c.size() ? TextPos.ofLeading(index + 1, 0) : TextPos.ofLeading(index, rows.get(i)[1]);
        }
        return TextPos.ofLeading(index, off);
    }

    // ================================================================ replace
    @FXML
    private void replaceKeyAction(KeyEvent event) {
        if (event.getCode() == KeyCode.ENTER) {
            replaceOneAction(null);
            event.consume();
        } else if (event.getCode() == KeyCode.ESCAPE && current() != null) {
            current().textarea.requestFocus();
        }
    }

    /** Compiled search pattern and replacement, or null (error shown). */
    private record ReplaceSpec(Pattern pattern, SearchEngine.Replacement replacement) {

    }

    private ReplaceSpec replaceSpec(Doc d) {
        String text = searchField.getText();
        if (text == null || text.isEmpty()) {
            setSearchCount(d, "Nothing to find");
            return null;
        }
        boolean expert = expertSearch.isSelected();
        Pattern p;
        try {
            p = SearchEngine.compile(text, expert);
        } catch (PatternSyntaxException ex) {
            setSearchCount(d, "Invalid regex");
            return null;
        }
        String repl = replaceField.getText() == null ? "" : replaceField.getText();
        try {
            return new ReplaceSpec(p, SearchEngine.replacement(repl, expert, p));
        } catch (IllegalArgumentException ex) {
            setSearchCount(d, "Invalid replacement");
            Alert a = new Alert(Alert.AlertType.WARNING, ex.getMessage());
            a.setHeaderText("Invalid replacement");
            a.initOwner(window());
            a.show();
            return null;
        }
    }

    /** True if the document can be changed now (shows a message if not). */
    private boolean canReplace(Doc d) {
        if (isReadOnly(d)) {
            new Alert(Alert.AlertType.INFORMATION, d.name() + " is opened read-only because it has more lines "
                    + "than the editor can display.").showAndWait();
            return false;
        }
        if (d.model.content().isIndexing()) {
            new Alert(Alert.AlertType.INFORMATION, "Please wait until the file is completely loaded.").showAndWait();
            return false;
        }
        return !running(d.saveTask) && d.textarea.isEditable();
    }

    /**
     * Replaces the selected match (undoable) and selects the next one. If the
     * selection is not a match, the next match is selected first.
     */
    @FXML
    private void replaceOneAction(ActionEvent event) {
        Doc d = current();
        if (d == null || !canReplace(d)) {
            return;
        }
        ReplaceSpec spec = replaceSpec(d);
        if (spec == null) {
            return;
        }
        if (d.searchResult == null || !samePattern(d.searchResult.pattern(), searchField.getText(),
                expertSearch.isSelected())) {
            runSearch(d, true);
            return;
        }
        SelectionSegment sel = d.textarea.getSelection();
        if (sel != null && !sel.isCollapsed()) {
            TextPos a = sel.getMin();
            TextPos b = sel.getMax();
            Found f = findMatch(d, spec.pattern(), a.index(), a.offset(), true);
            if (f != null && samePos(f.start(), a) && samePos(f.end(), b)) {
                // the editor knows only line breaks: CR/LF and CR become LF
                String repl = spec.replacement().expand(f.match()).replace("\r\n", "\n").replace('\r', '\n');
                TextPos end = d.textarea.replaceText(a, b, repl);
                d.textarea.select(end);
            }
        }
        findNext();
    }

    private static boolean samePos(TextPos p, TextPos q) {
        return p.index() == q.index() && p.offset() == q.offset();
    }

    /**
     * Replaces all matches of the whole document in the background. The
     * result is written into a working copy of the file, which the document
     * shows (modified) until it is saved.
     */
    @FXML
    private void replaceAllAction(ActionEvent event) {
        Doc d = current();
        if (d == null || !canReplace(d)) {
            return;
        }
        ReplaceSpec spec = replaceSpec(d);
        if (spec == null) {
            return;
        }
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                "Replace all occurrences of \"" + searchField.getText() + "\" with \"" + replaceField.getText()
                + "\" in " + d.name() + "?\n\nThis cannot be undone with Undo. The result is written into a "
                + "working copy, which needs free disk space of about the size of the file. The file itself is only "
                + "changed when you save; close without saving to discard the changes.",
                ButtonType.OK, ButtonType.CANCEL);
        confirm.setTitle("Replace All");
        confirm.setHeaderText(null);
        confirm.initOwner(window());
        confirm.showAndWait();
        if (confirm.getResult() != ButtonType.OK) {
            return;
        }
        final Path tmp;
        try {
            tmp = createWorkingCopy(d);
        } catch (IOException ex) {
            util.showError("Cannot create a temporary file", ex);
            return;
        }
        final DocumentSnapshot snap = d.model.content().snapshot();
        final DocumentEncoding enc = d.encoding;
        final int caretLine = d.textarea.getCaretPosition() == null ? 0 : d.textarea.getCaretPosition().index();
        final int gen = d.generation;
        d.textarea.setEditable(false);
        Task<Long> task = new Task<>() {
            @Override
            protected Long call() throws Exception {
                updateMessage("Replacing…");
                return SearchEngine.replaceAll(snap, spec.pattern(), spec.replacement(), tmp, enc,
                        (done, total, found) -> {
                            updateProgress(done, Math.max(total, 1));
                            updateMessage("Replacing… " + String.format("%,d", found) + " replaced");
                        }, this::isCancelled);
            }
        };
        Runnable restore = () -> {
            deleteQuietly(tmp);
            if (gen == d.generation && d.textarea != null) {
                d.textarea.setEditable(true);
            }
        };
        task.setOnSucceeded(e -> {
            Long count = task.getValue();
            if (gen != d.generation || count == null) {
                restore.run();
                return;
            }
            if (count == 0) {
                restore.run();
                setSearchCount(d, "0 replaced");
                return;
            }
            loadFile(d, d.file, tmp, enc, caretLine);
            setSearchCount(d, String.format("%,d replaced", count));
        });
        task.setOnCancelled(e -> restore.run());
        task.setOnFailed(e -> {
            restore.run();
            Throwable ex = task.getException();
            util.showError("Error while replacing", ex instanceof Exception x ? x : new Exception(ex));
        });
        d.saveTask = task;
        submit(task);
    }

    private static boolean sameDirectory(Path a, Path b) {
        Path pa = a.toAbsolutePath().normalize().getParent();
        Path pb = b.toAbsolutePath().normalize().getParent();
        return pa != null && pa.equals(pb);
    }

    /** New temporary file for the result of "Replace All", next to the file if possible. */
    private static Path createWorkingCopy(Doc d) throws IOException {
        Path tmp = null;
        if (d.file != null && d.file.getParentFile() != null) {
            try {
                tmp = Files.createTempFile(d.file.getParentFile().toPath(), "." + d.file.getName() + ".",
                        ".jeditfx-replace");
            } catch (IOException ex) {
                LOG.log(Level.FINE, "Working copy next to the file", ex);
            }
        }
        if (tmp == null) {
            tmp = Files.createTempFile("jeditfx-", ".replace");
        }
        tmp.toFile().deleteOnExit();
        return tmp;
    }

    /** Deletes the unsaved result of "Replace All" (the document must be released). */
    private static void discardWorkingCopy(Doc d) {
        if (d.workingCopy != null) {
            deleteQuietly(d.workingCopy);
            d.workingCopy = null;
        }
    }

    private static void deleteQuietly(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException ex) {
            LOG.log(Level.FINE, "Deleting " + p, ex);
        }
    }

    // ====================================================== settings / access
    /** True while any document still loads, searches or saves (self test). */
    public boolean isBusy() {
        for (Doc d : docs()) {
            if (running(d.indexTask) || running(d.searchTask) || running(d.saveTask)) {
                return true;
            }
        }
        return false;
    }

    /** One line per open document, used by the self test of the native build. */
    public String selfTestReport() {
        StringBuilder sb = new StringBuilder();
        for (Doc d : docs()) {
            sb.append("tab=").append(d.name())
                    .append(" | ").append(d.linesText)
                    .append(" | ").append(d.sizeText)
                    .append(" | encoding=").append(d.encoding == null ? "-" : d.encoding.displayName())
                    .append(" | language=").append(d.decorator.language())
                    .append(" | editable=").append(d.textarea.isEditable())
                    .append('\n');
        }
        return sb.toString();
    }

    public CodeArea getTextarea() {
        return area();
    }

    public ExecutorService getExecutor() {
        return executor;
    }

    public boolean getWrapText() {
        return wrapTextCheckBox.isSelected();
    }

    public void setWrapText(boolean val) {
        wrapTextCheckBox.setSelected(val);
    }

    public int getFontSize() {
        return fontSize;
    }

    public void setFontSize(int fontSize) {
        this.fontSize = fontSize;
        for (Doc d : docs()) {
            if (d.textarea != null) {
                d.textarea.setFont(Font.font("Monospaced", fontSize));
            }
        }
    }
}
