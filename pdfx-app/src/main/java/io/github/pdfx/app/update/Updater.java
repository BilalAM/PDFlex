package io.github.pdfx.app.update;

import io.github.pdfx.app.Fx;
import io.github.pdfx.app.I18n;
import io.github.pdfx.app.PdfxApp;
import io.github.pdfx.core.content.Json;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.TextArea;
import javafx.scene.layout.VBox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Updates from the project's GitHub releases, checked once when the app starts (never while it is used):
 * the latest release's update.json says which version it is and where its program files are. If it is
 * newer, the user chooses Install update or Not now; "Not now" asks again at the next start. Installing
 * downloads the program files (the bundled Java stays), checks their SHA-256 fingerprint, unpacks them,
 * closes the app (asking to save documents) and lets {@link ApplyUpdate} swap them in and restart.
 */
public final class Updater {

    private static final Logger LOG = LoggerFactory.getLogger(Updater.class);

    /** The public repository the releases come from. */
    public static final String REPO = "BilalAM/PDFlex";
    static final String MANIFEST = "https://github.com/" + REPO + "/releases/latest/download/update.json";

    /** A release as update.json describes it; url, sha256 and size are for this computer's kind (Windows / Mac). */
    record Release(String version, String notes, String windowsUrl, String windowsSha256, long windowsSize,
                   int runtime, String page) {
    }

    /** "windows" or "mac": which entry of update.json is for this computer. */
    static String platform() {
        return windows() ? "windows" : mac() ? "mac" : "other";
    }

    static boolean mac() {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("mac");
    }

    private Updater() {
    }

    /** True when running as the installed program (not from the development build). */
    static boolean installed() {
        return System.getProperty("jpackage.app-path") != null || Boolean.getBoolean("pdfx.update.test");
    }

    static boolean windows() {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
    }

    /**
     * Called once at start-up: says how the last update went, then looks for a new one in the background.
     *
     * @param closeAll closes all documents (asking to save them); false if the user cancelled
     */
    public static void startupCheck(BooleanSupplier closeAll, java.util.function.Consumer<String> status) {
        showLastResult(status);
        if (!installed() || System.getProperty("pdfx.snapshot") != null) {
            return;
        }
        Thread t = new Thread(() -> {
            try {
                Release r = fetch(System.getProperty("pdfx.update.manifest", MANIFEST));
                if (r != null && newer(r.version(), PdfxApp.VERSION)) {
                    Platform.runLater(() -> offer(r, closeAll));
                }
            } catch (Exception e) {
                LOG.info("no update information: {}", e.toString()); // offline: nothing to say
            }
        }, "pdfx-update-check");
        t.setDaemon(true);
        t.start();
    }

    /**
     * Help › Check for Updates (and the About window): asks GitHub now and says what it found. Only when the
     * user asks; the app itself checks only at start-up.
     */
    public static void checkNow(BooleanSupplier closeAll) {
        Task<Release> task = new Task<>() {
            @Override
            protected Release call() throws Exception {
                return fetch(System.getProperty("pdfx.update.manifest", MANIFEST));
            }
        };
        task.setOnSucceeded(e -> {
            Release r = task.getValue();
            if (r != null && newer(r.version(), PdfxApp.VERSION)) {
                offer(r, closeAll);
            } else {
                Fx.info(I18n.t("update.title"), I18n.t("update.upToDate", PdfxApp.VERSION));
            }
        });
        task.setOnFailed(e -> Fx.showError(I18n.t("update.title"), I18n.t("update.checkFailed"),
                task.getException()));
        Thread t = new Thread(task, "pdfx-update-check-now");
        t.setDaemon(true);
        t.start();
    }

    /** "Updated to 0.3.0" or the reason it did not work, after a restart by {@link ApplyUpdate}. */
    private static void showLastResult(java.util.function.Consumer<String> status) {
        Path f = ApplyUpdate.dir().resolve("result.txt");
        if (!Files.isRegularFile(f)) {
            return;
        }
        try {
            String s = Files.readString(f).strip();
            Files.deleteIfExists(f);
            Platform.runLater(() -> {
                if (s.startsWith("ok")) {
                    status.accept(I18n.t("update.done", PdfxApp.VERSION));
                } else {
                    Fx.showError(I18n.t("update.title"), I18n.t("update.failed",
                            s.replaceFirst("^failed\\s*", "")));
                }
            });
        } catch (IOException ignored) {
            // shown next time
        }
    }

    private static HttpClient client() {
        return HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(10)).build();
    }

    @SuppressWarnings("unchecked")
    static Release fetch(String url) throws IOException, InterruptedException {
        HttpResponse<String> res = client().send(HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(15)).header("User-Agent", "PDFx-updater").GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (res.statusCode() != 200) {
            return null;
        }
        return parse(res.body());
    }

    @SuppressWarnings("unchecked")
    static Release parse(String json) {
        Map<String, Object> m = (Map<String, Object>) Json.parse(json);
        Map<String, Object> win = (Map<String, Object>) m.getOrDefault(platform(), Map.of());
        return new Release(String.valueOf(m.get("version")), String.valueOf(m.getOrDefault("notes", "")),
                (String) win.get("url"), (String) win.get("sha256"),
                win.get("size") instanceof Number n ? n.longValue() : -1,
                m.get("runtime") instanceof Number n ? n.intValue() : 0,
                String.valueOf(m.getOrDefault("page", "https://github.com/" + REPO + "/releases/latest")));
    }

    /** True if version {@code a} is newer than {@code b} ("0.10.0" is newer than "0.9.3"). */
    static boolean newer(String a, String b) {
        String[] x = a.replaceFirst("^v", "").split("[.-]");
        String[] y = b.replaceFirst("^v", "").split("[.-]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? num(x[i]) : 0;
            int q = i < y.length ? num(y[i]) : 0;
            if (p != q) {
                return p > q;
            }
        }
        return false;
    }

    private static int num(String s) {
        try {
            return Integer.parseInt(s.replaceAll("\\D.*", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ------------------------------------------------------------------ asking and installing

    static void offer(Release r, BooleanSupplier closeAll) {
        ButtonType install = new ButtonType(I18n.t("update.install"), ButtonBar.ButtonData.OK_DONE);
        ButtonType later = new ButtonType(I18n.t("update.later"), ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert a = new Alert(Alert.AlertType.INFORMATION, "", install, later);
        a.initOwner(Fx.owner());
        a.setTitle(I18n.t("update.title"));
        a.setHeaderText(I18n.t("update.header", r.version(), PdfxApp.VERSION));
        VBox body = new VBox(8);
        if (r.notes() != null && !r.notes().isBlank()) {
            body.getChildren().add(new Label(I18n.t("update.whatsNew")));
            TextArea notes = new TextArea(r.notes().strip());
            notes.setEditable(false);
            notes.setWrapText(true);
            notes.setPrefRowCount(Math.min(10, Math.max(3, r.notes().split("\\R").length + 1)));
            notes.setPrefColumnCount(46);
            body.getChildren().add(notes);
        }
        Label how = new Label(I18n.t("update.howItWorks"));
        how.setWrapText(true);
        how.setMaxWidth(520);
        body.getChildren().add(how);
        a.getDialogPane().setContent(body);
        if (a.showAndWait().filter(b -> b == install).isEmpty()) {
            return; // asked again at the next start
        }
        if ((!windows() && !mac()) || r.windowsUrl() == null || Runtime.version().feature() < r.runtime()) {
            // not something this copy can install by itself: the full download instead
            Fx.info(I18n.t("update.title"), I18n.t("update.manual"));
            PdfxApp.hostServices().showDocument(r.page());
            return;
        }
        if (System.getProperty("jpackage.app-path") == null) {
            PdfxApp.hostServices().showDocument(r.page()); // a development build cannot replace itself
            return;
        }
        Path exe = Path.of(System.getProperty("jpackage.app-path", ""));
        // Windows: PDFx\PDFx.exe next to PDFx\app; Mac: PDFx.app/Contents/MacOS/PDFx and Contents/app
        Path appDir = exe.getParent() == null ? null
                : mac() ? exe.getParent().resolveSibling("app") : exe.getParent().resolve("app");
        if (mac() && exe.getParent() != null) {
            exe = exe.getParent().getParent().getParent(); // the PDFx.app bundle: started again with "open"
        }
        if (appDir == null || !writable(appDir)) {
            Fx.info(I18n.t("update.title"), I18n.t("update.notWritable", appDir == null ? exe : appDir.getParent()));
            PdfxApp.hostServices().showDocument(r.page());
            return;
        }
        download(r, exe, appDir, closeAll);
    }

    private static boolean writable(Path dir) {
        try {
            Path probe = Files.createTempFile(dir.getParent(), ".pdfx-update", ".tmp");
            Files.delete(probe);
            return Files.isWritable(dir);
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static void download(Release r, Path exe, Path appDir, BooleanSupplier closeAll) {
        Path dir = ApplyUpdate.dir();
        Path zip = dir.resolve("PDFx-update.zip");
        Path staged = dir.resolve("staged");
        Task<Void> task = new Task<>() {
            @Override
            protected Void call() throws Exception {
                Files.createDirectories(dir);
                updateMessage(I18n.t("update.downloading"));
                HttpResponse<InputStream> res = client().send(HttpRequest.newBuilder(URI.create(r.windowsUrl()))
                        .header("User-Agent", "PDFx-updater").GET().build(), HttpResponse.BodyHandlers.ofInputStream());
                if (res.statusCode() != 200) {
                    throw new IOException("the download was refused (HTTP " + res.statusCode() + ")");
                }
                long total = r.windowsSize() > 0 ? r.windowsSize()
                        : res.headers().firstValueAsLong("Content-Length").orElse(-1);
                MessageDigest sha = MessageDigest.getInstance("SHA-256");
                long done = 0;
                try (InputStream in = res.body(); OutputStream out = Files.newOutputStream(zip)) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (isCancelled()) {
                            return null;
                        }
                        out.write(buf, 0, n);
                        sha.update(buf, 0, n);
                        done += n;
                        updateProgress(done, total > 0 ? total : done * 2);
                    }
                }
                String got = HexFormat.of().formatHex(sha.digest());
                if (r.windowsSha256() == null || !got.equalsIgnoreCase(r.windowsSha256())) {
                    throw new IOException("the downloaded file is damaged (its fingerprint does not match)");
                }
                updateMessage(I18n.t("update.unpacking"));
                ApplyUpdate.deleteTree(staged);
                unzip(zip, staged);
                if (!Files.isRegularFile(staged.resolve("PDFx.cfg"))) {
                    throw new IOException("the update does not contain the program files");
                }
                Files.deleteIfExists(zip);
                return null;
            }
        };
        ProgressBar bar = new ProgressBar();
        bar.setPrefWidth(380);
        bar.progressProperty().bind(task.progressProperty());
        Label msg = new Label();
        msg.textProperty().bind(task.messageProperty());
        Alert progress = new Alert(Alert.AlertType.NONE, "", ButtonType.CANCEL);
        progress.initOwner(Fx.owner());
        progress.setTitle(I18n.t("update.title"));
        progress.setHeaderText(I18n.t("update.header", r.version(), PdfxApp.VERSION));
        progress.getDialogPane().setContent(new VBox(10, msg, bar));
        task.setOnSucceeded(e -> {
            progress.setResult(ButtonType.OK);
            progress.close();
            if (!task.isCancelled()) {
                restartInto(r, exe, appDir, staged, closeAll);
            }
        });
        task.setOnFailed(e -> {
            progress.setResult(ButtonType.OK);
            progress.close();
            Fx.showError(I18n.t("update.title"), I18n.t("update.downloadFailed",
                    task.getException() == null ? "" : task.getException().getMessage()), task.getException());
        });
        Thread t = new Thread(task, "pdfx-update-download");
        t.setDaemon(true);
        t.start();
        progress.showAndWait().filter(b -> b == ButtonType.CANCEL).ifPresent(b -> task.cancel());
    }

    /** Unpacks the program files, refusing entries that would land outside the folder. */
    static void unzip(Path zip, Path target) throws IOException {
        Files.createDirectories(target);
        Path root = target.toAbsolutePath().normalize();
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                Path p = root.resolve(e.getName()).normalize();
                if (!p.startsWith(root)) {
                    throw new IOException("unsafe file name in the update: " + e.getName());
                }
                if (e.isDirectory()) {
                    Files.createDirectories(p);
                } else {
                    Files.createDirectories(p.getParent());
                    Files.copy(in, p, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    /** Closes the app (asking to save documents) and starts the helper that installs the update. */
    private static void restartInto(Release r, Path exe, Path appDir, Path staged, BooleanSupplier closeAll) {
        if (!closeAll.getAsBoolean()) {
            Fx.info(I18n.t("update.title"), I18n.t("update.cancelledClose"));
            return;
        }
        try {
            // the helper runs from a copy of the program file, which is about to be replaced
            Path jar = Path.of(Updater.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path helper = ApplyUpdate.dir().resolve("pdfx-updater.jar");
            Files.copy(jar, helper, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            Path javaHome = Path.of(System.getProperty("java.home"));
            Path java = javaHome.resolve("bin").resolve(windows() ? "javaw.exe" : "java");
            List<String> cmd = List.of(java.toString(), "-cp", helper.toString(), ApplyUpdate.class.getName(),
                    Long.toString(ProcessHandle.current().pid()), appDir.toString(), staged.toString(), exe.toString(),
                    r.version());
            new ProcessBuilder(cmd).directory(ApplyUpdate.dir().toFile()).start();
        } catch (Exception e) {
            Fx.showError(I18n.t("update.title"), I18n.t("update.failed", e.getMessage()), e);
            return;
        }
        Platform.exit();
        Thread exit = new Thread(() -> {
            try {
                Thread.sleep(3000);
            } catch (InterruptedException ignored) {
                // exit now
            }
            System.exit(0);
        });
        exit.setDaemon(true);
        exit.start();
    }
}
