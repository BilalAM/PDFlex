package io.github.pdfx.app.update;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * The small helper that installs a downloaded update. It runs as its own process (with the app's own Java)
 * after the app has closed, because Windows keeps a running program's files locked:
 * <ol>
 *   <li>waits until the app has exited;</li>
 *   <li>moves the current program files ("app" folder) aside as a backup;</li>
 *   <li>moves the new program files in;</li>
 *   <li>if anything fails, puts the backup back, so the old version keeps working;</li>
 *   <li>starts the app again.</li>
 * </ol>
 * Uses nothing but the JDK (no JavaFX): it runs from a copy of the app's jar.
 *
 * <p>Arguments: process id of the app, the app folder, the staged new app folder, the program to start
 * again, the new version.
 */
public final class ApplyUpdate {

    private ApplyUpdate() {
    }

    public static void main(String[] args) {
        if (args.length < 5) {
            return;
        }
        long pid = Long.parseLong(args[0]);
        Path appDir = Path.of(args[1]);
        Path staged = Path.of(args[2]);
        Path exe = Path.of(args[3]);
        String version = args[4];
        try {
            log("installing " + version + " into " + appDir);
            ProcessHandle.of(pid).ifPresent(h -> {
                try {
                    h.onExit().get(90, TimeUnit.SECONDS);
                } catch (Exception e) {
                    log("the app did not exit in time: " + e);
                }
            });
            Thread.sleep(800); // let Windows release the files
            install(appDir, staged);
            result("ok " + version);
            log("done");
        } catch (Exception e) {
            log("failed: " + stack(e));
            result("failed " + e.getMessage());
        }
        try {
            if (exe.toString().endsWith(".app")) {
                // macOS: the changed bundle gets its (ad-hoc) signature again, then opens as a normal app
                try {
                    Process sign = new ProcessBuilder("/usr/bin/codesign", "--force", "--deep", "--sign", "-",
                            exe.toString()).redirectErrorStream(true).start();
                    String out = new String(sign.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                    sign.waitFor(60, TimeUnit.SECONDS);
                    log("codesign: " + sign.exitValue() + " " + out.strip());
                } catch (Exception e) {
                    log("codesign failed: " + e);
                }
                new ProcessBuilder("/usr/bin/open", "-n", exe.toString()).start();
            } else {
                new ProcessBuilder(exe.toString()).directory(exe.getParent().toFile()).start();
            }
        } catch (IOException e) {
            log("could not start the app again: " + e);
        }
    }

    static void install(Path appDir, Path staged) throws IOException, InterruptedException {
        if (!Files.isRegularFile(staged.resolve("PDFx.cfg"))) {
            throw new IOException("the downloaded update is incomplete");
        }
        Path backup = appDir.resolveSibling("app.old");
        deleteTree(backup);
        // the files may stay locked for a moment (an antivirus scan): try for up to 30 seconds
        IOException last = null;
        for (int i = 0; i < 60; i++) {
            try {
                Files.move(appDir, backup);
                last = null;
                break;
            } catch (IOException e) {
                last = e;
                Thread.sleep(500);
            }
        }
        if (last != null) {
            throw new IOException("the program files are in use (" + last.getMessage() + ")", last);
        }
        try {
            try {
                Files.move(staged, appDir);
            } catch (IOException differentDrive) {
                copyTree(staged, appDir); // the update was staged on another drive
            }
        } catch (IOException e) {
            // put the old version back
            deleteTree(appDir);
            Files.move(backup, appDir);
            throw e;
        }
        try {
            deleteTree(backup);
            deleteTree(staged);
        } catch (IOException e) {
            log("could not remove the old files: " + e);
        }
    }

    static void copyTree(Path from, Path to) throws IOException {
        try (Stream<Path> s = Files.walk(from)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                Path t = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(t);
                } else {
                    Files.copy(p, t, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    static Path dir() {
        return Path.of(System.getProperty("user.home"), ".pdfx", "updates");
    }

    /** What the app shows when it starts again ("ok 0.3.0" or "failed ..."). */
    private static void result(String s) {
        try {
            Files.createDirectories(dir());
            Files.writeString(dir().resolve("result.txt"), s, StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // nothing to show then
        }
    }

    private static void log(String s) {
        try {
            Files.createDirectories(dir());
            Files.writeString(dir().resolve("update.log"), LocalDateTime.now() + "  " + s + System.lineSeparator(),
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // no log
        }
    }

    private static String stack(Throwable t) {
        StringWriter w = new StringWriter();
        t.printStackTrace(new PrintWriter(w));
        return w.toString();
    }
}
