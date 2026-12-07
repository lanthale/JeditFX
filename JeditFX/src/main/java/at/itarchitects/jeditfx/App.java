package at.itarchitects.jeditfx;

import java.io.File;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.Stage;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.FileHandler;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;
import javafx.scene.image.Image;
import javafx.stage.WindowEvent;
import org.kordamp.ikonli.IkonHandler;
import org.kordamp.ikonli.fontawesome.FontAwesomeIkonHandler;
import org.kordamp.ikonli.javafx.IkonResolver;
import org.kordamp.ikonli.themify.ThemifyIkonHandler;
import us.hebi.graalvm.reachability.annotations.Reachable;
import us.hebi.graalvm.reachability.annotations.ReachableFxResources;

/**
 * JavaFX App.
 * <p>
 * The annotations generate the GraalVM reachability metadata for the native
 * build at compile time: FXML/CSS (and the classes they use reflectively),
 * the images and the icon fonts of Ikonli.
 */
@ReachableFxResources({
    "/fxml/*.fxml",
    "/fxml/*.css",
    "/img/*.png"
})
@Reachable(condition = Object.class, resources = {
    "/META-INF/resources/fontawesome/**",
    "/META-INF/resources/themify/**"
})
// enums the FXML loader converts attribute values into (e.g. shortcut="DOWN")
@Reachable(classes = {
    javafx.scene.input.KeyCombination.ModifierValue.class,
    javafx.scene.input.KeyCode.class
})
public class App extends Application {

    private static Scene scene;
    Parent root;

    private static final String WINDOW_POSITION_X = "Window_Position_X";
    private static final String WINDOW_POSITION_Y = "Window_Position_Y";
    private static final String WINDOW_WIDTH = "Window_Width";
    private static final String WINDOW_HEIGHT = "Window_Height";
    private static final String WINDOW_MAXIMIZED = "Window_Maximized";
    private static final double DEFAULT_X = 100;
    private static final double DEFAULT_Y = 200;
    private static final double DEFAULT_WIDTH = 700;
    private static final double DEFAULT_HEIGHT = 500;
    private static final boolean DEFAULT_MAXIMIZED = false;
    private static final String NODE_NAME = "JeditFX";
    private static final long MAIN_START = System.nanoTime();
    private static final Logger LOG = Logger.getLogger("at.itarchitects.jeditfx");
    private FXMLLoader fxmlLoader;
    private static File fileToLoad;
    private static Stage stageRef;
    private static volatile boolean started;
    private static JEditFXController controller;

    /** Command line of main(). */
    private static List<String> commandLine = List.of();

    /** Files the OS asked to open before the window was ready. */
    private static final List<File> pendingFiles = new ArrayList<>();

    /** Called from any thread when the OS asks to open files. */
    private static void requestOpen(List<File> requested) {
        List<File> files = new ArrayList<>();
        for (File f : requested) {
            if (f.isFile()) {
                files.add(f);
            }
        }
        LOG.log(Level.INFO, "Open files request: {0}", files);
        if (files.isEmpty()) {
            return;
        }
        synchronized (pendingFiles) {
            if (!started) {
                pendingFiles.addAll(files); // taken by start()
                return;
            }
        }
        Platform.runLater(() -> openFromSystem(files));
    }

    /** Opens files requested by the OS (FX thread, after start()). */
    private static void openFromSystem(List<File> files) {
        controller.openFiles(files);
        if (stageRef != null) {
            if (stageRef.isIconified()) {
                stageRef.setIconified(false);
            }
            stageRef.toFront();
        }
    }

    /**
     * In the native image the Ikonli icon packs are not found by the service
     * loader (the native build excludes the broken IkonliIkonResolver entry of
     * ikonli-core and with it the whole IkonHandler service), so the packs used
     * by the FXML are registered here, including their fonts.
     */
    private static void registerIconFontsInNativeImage() {
        if (System.getProperty("org.graalvm.nativeimage.imagecode") == null) {
            return; // JVM: found via META-INF/services
        }
        IkonResolver resolver = IkonResolver.getInstance();
        for (IkonHandler handler : new IkonHandler[]{new FontAwesomeIkonHandler(), new ThemifyIkonHandler()}) {
            java.net.URL font = handler.getFontResource();
            if (font != null) {
                handler.setFont(javafx.scene.text.Font.loadFont(font.toExternalForm(), 16));
            }
            resolver.registerHandler(handler);
        }
    }

    @Override
    public void start(Stage stage) throws IOException {
        // Pull the saved preferences and set the stage size and start location

        Preferences pref = Preferences.userRoot().node(NODE_NAME);
        double x = pref.getDouble(WINDOW_POSITION_X, DEFAULT_X);
        double y = pref.getDouble(WINDOW_POSITION_Y, DEFAULT_Y);
        double width = pref.getDouble(WINDOW_WIDTH, DEFAULT_WIDTH);
        double height = pref.getDouble(WINDOW_HEIGHT, DEFAULT_HEIGHT);
        boolean maximized = pref.getBoolean(WINDOW_MAXIMIZED, DEFAULT_MAXIMIZED);
        stage.setMaximized(true);
        stage.setX(x);
        stage.setY(y);
        stage.setWidth(width);
        stage.setHeight(height);
        stage.setMaximized(maximized);

        stage.setOnCloseRequest((final WindowEvent event) -> {
            // the controller asks for unsaved changes and exits itself
            event.consume();
            controller.exit();
        });

        registerIconFontsInNativeImage();
        if (fxmlLoader == null) {
            fxmlLoader = new FXMLLoader(getClass().getResource("/fxml/jeditform.fxml"));
        }
        if (root == null) {
            root = (Parent) fxmlLoader.load();
        }
        if (scene == null) {
            scene = new Scene(root, 640, 480);
        }
        scene.getStylesheets().add(getClass().getResource("/fxml/style.css").toExternalForm());

        if (controller == null) {
            controller = fxmlLoader.getController();
        }
        controller.init(stage);
        controller.setWrapText(pref.getBoolean("WRAPTEXT", false));
        controller.setFontSize(pref.getInt("FONTSIZE", 11));

        stage.setScene(scene);
        stage.getIcons().add(new Image(getClass().getResourceAsStream("/img/icon_256x256.png")));
        stage.show();

        stageRef = stage;
        List<File> toOpen = new ArrayList<>();
        for (String arg : commandLine) {
            File f = new File(arg);
            if (f.isFile()) {
                toOpen.add(f);
            }
        }
        synchronized (pendingFiles) {
            started = true;
            toOpen.addAll(pendingFiles);
            pendingFiles.clear();
        }
        if (!toOpen.isEmpty()) {
            LOG.log(Level.INFO, "Opening at start: {0}", toOpen);
            controller.openFiles(toOpen);
        }
        if (Boolean.getBoolean("jeditfx.selftest")) {
            startSelfTest();
        }
    }

    /**
     * Self test for the native build ({@code -Djeditfx.selftest=true}):
     * reports the startup time, waits until the files given on the command
     * line are loaded, prints the state of every tab and exits.
     * {@code -Djeditfx.selftest.minMs=...} waits at least that long, e.g. for
     * files sent by the Finder as open-files event.
     */
    private static void startSelfTest() {
        long shown = System.nanoTime();
        System.out.println("SELFTEST startup-ms=" + (shown - MAIN_START) / 1_000_000);
        javafx.animation.Timeline poll = new javafx.animation.Timeline();
        poll.getKeyFrames().add(new javafx.animation.KeyFrame(javafx.util.Duration.millis(200), e -> {
            long elapsed = System.nanoTime() - shown;
            boolean timeout = elapsed > 60_000_000_000L;
            boolean waited = elapsed >= Long.getLong("jeditfx.selftest.minMs", 0L) * 1_000_000L;
            if ((waited && !controller.isBusy()) || timeout) {
                poll.stop();
                System.out.print(controller.selfTestReport());
                System.out.println("SELFTEST " + (timeout ? "TIMEOUT" : "OK") + " total-ms="
                        + (System.nanoTime() - MAIN_START) / 1_000_000);
                System.out.flush();
                Runtime.getRuntime().halt(timeout ? 1 : 0);
            }
        }));
        poll.setCycleCount(javafx.animation.Animation.INDEFINITE);
        poll.play();
    }

    public static void saveSettings(Stage stage, JEditFXController controller) {
        Preferences preferences = Preferences.userRoot().node(NODE_NAME);
        preferences.putDouble(WINDOW_POSITION_X, stage.getX());
        preferences.putDouble(WINDOW_POSITION_Y, stage.getY());
        preferences.putDouble(WINDOW_WIDTH, stage.getWidth());
        preferences.putDouble(WINDOW_HEIGHT, stage.getHeight());
        preferences.putBoolean(WINDOW_MAXIMIZED, stage.isMaximized());
        preferences.putBoolean("WRAPTEXT", controller.getWrapText());
        preferences.putInt("FONTSIZE", controller.getFontSize());
        controller.getExecutor().shutdownNow();
        try {
            preferences.flush();
        } catch (BackingStoreException ex) {
            Logger.getLogger(App.class.getName()).log(Level.SEVERE, null, ex);
        }
    }

    public static File getFileToLoad() {
        return fileToLoad;
    }

    /**
     * Returns the application data path, path is returned with ending /
     *
     * @return
     */
    public static String getAppData() {
        String path = "";
        String OS = System.getProperty("os.name").toUpperCase();
        if (OS.contains("WIN")) {
            path = System.getenv("APPDATA");
        } else if (OS.contains("MAC")) {
            path = System.getProperty("user.home") + "/Library/Application Support";
        } else if (OS.contains("NUX")) {
            path = System.getProperty("user.home");
        } else {
            path = System.getProperty("user.dir");
        }

        path = path + File.separator + "JEditFX";
        if (new File(path).exists() == false) {
            new File(path).mkdirs();
        }

        return path;
    }

    public static void main(String[] args) {
        try {
            String appData = getAppData();
            Logger logger = Logger.getLogger("at.itarchitects.jeditfx");
            File logFile = new File(appData + File.separator + "jeditfx.log");
            Handler handler = new FileHandler(logFile.getAbsolutePath(), 50000, 1, false);
            logger.addHandler(handler);
            logger.setLevel(Level.ALL);
            handler.setFormatter(new SimpleFormatter());
            Logger.getLogger(App.class.getName()).log(Level.SEVERE, "Starting app");
            commandLine = List.of(args);
            if (System.getProperty("os.name", "").toLowerCase().contains("mac")) {
                // files of the Finder / Dock, before JavaFX starts (see MacOpenFiles)
                MacOpenFiles.install(f -> requestOpen(List.of(f)));
            }
            launch(args);
            Logger.getLogger(App.class.getName()).log(Level.SEVERE, "finished");
        } catch (IOException | SecurityException ex) {
            Logger.getLogger(App.class.getName()).log(Level.SEVERE, null, ex);
        }
    }

}
