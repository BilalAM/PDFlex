package io.github.pdfx.app;

import atlantafx.base.theme.PrimerDark;
import atlantafx.base.theme.PrimerLight;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javafx.application.Application;
import javafx.application.HostServices;
import javafx.application.Platform;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** JavaFX entry point. */
public final class PdfxApp extends Application {

    private static final Logger LOG = LoggerFactory.getLogger(PdfxApp.class);
    /** The application's name (window title, menus, home page); set "app.name" in messages.properties. */
    public static final String NAME = I18n.has("app.name") ? I18n.t("app.name") : "PDFx";
    /** The app's version (version.properties; the release build writes the release's number into it). */
    public static final String VERSION = buildInfo().getProperty("version", "0.0.0").strip();

    /** When this version was built and published (ISO date-time, UTC), or empty for a development build. */
    public static final String BUILT = buildInfo().getProperty("built", "").strip();

    private static java.util.Properties info;

    private static synchronized java.util.Properties buildInfo() {
        if (info == null) {
            info = new java.util.Properties();
            try (var in = PdfxApp.class.getResourceAsStream("version.properties")) {
                if (in != null) {
                    info.load(in);
                }
            } catch (java.io.IOException e) {
                // defaults
            }
        }
        return info;
    }

    private static HostServices hostServices;
    private static MainWindow window;

    public static HostServices hostServices() {
        return hostServices;
    }

    public static void applyTheme(boolean dark) {
        Application.setUserAgentStylesheet(dark ? new PrimerDark().getUserAgentStylesheet()
                : new PrimerLight().getUserAgentStylesheet());
    }

    @Override
    public void start(Stage stage) {
        hostServices = getHostServices();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            LOG.error("Uncaught exception on {}", t.getName(), e);
            if (Platform.isFxApplicationThread()) {
                Fx.showError(I18n.t("error.unexpected"), e);
            }
        });
        applyTheme(AppPrefs.darkTheme());
        stage.getIcons().addAll(AppLogo.icons());
        AppLogo.installTaskbarIcon();
        window = new MainWindow(stage);
        window.show();
        installOpenFileHandler();
        List<Path> files = new ArrayList<>();
        for (String arg : getParameters().getRaw()) {
            if (arg == null || arg.isBlank() || arg.startsWith("-")) {
                continue;
            }
            Path p = Path.of(arg);
            if (Files.isRegularFile(p)) {
                files.add(p);
            } else {
                LOG.warn("Not a file: {}", arg);
            }
        }
        files.forEach(window::open);
        DevSnapshot.scheduleIfRequested(stage, window);
    }

    /** Files the system asked us to open before the window existed. */
    private static final List<Path> PENDING = new ArrayList<>();

    /** Files the system asked us to open (Finder, Dock), before or after the window exists. */
    static void openFromSystem(List<Path> files) {
        synchronized (PENDING) {
            PENDING.addAll(files);
        }
        try {
            Platform.runLater(PdfxApp::drainPending);
        } catch (IllegalStateException toolkitNotStarted) {
            // too early: start() opens them
        }
    }

    /** The system asks the app to quit (macOS): unsaved documents are offered for saving first. */
    static void requestQuit(java.awt.desktop.QuitResponse response) {
        try {
            Platform.runLater(() -> {
                if (window == null || window.quitRequested()) {
                    AppPrefs.flush();
                    response.performQuit();
                } else {
                    response.cancelQuit();
                }
            });
        } catch (IllegalStateException toolkitGone) {
            response.performQuit();
        }
    }

    private static void drainPending() {
        if (window == null) {
            return; // start() drains the queue once the window exists
        }
        List<Path> files;
        synchronized (PENDING) {
            files = new ArrayList<>(PENDING);
            PENDING.clear();
        }
        files.forEach(window::open);
        window.toFront();
    }

    private void installOpenFileHandler() {
        drainPending();
    }

    @Override
    public void stop() {
        AppPrefs.flush();
    }
}
