package io.github.pdfx.app;

import javafx.application.Application;

/**
 * Plain main class. Launching through a class that does not extend {@link Application} lets the app
 * run from the classpath (fat directory / jpackage) without JavaFX module-path setup.
 */
public final class Launcher {

    private Launcher() {
    }

    public static void main(String[] args) {
        System.setProperty("apple.awt.application.name", "PDFx");
        // JavaFX clamps GPU textures to 4096 px by default (PrismSettings), far below what current GPUs
        // support (16384 on Apple Silicon / modern Windows & Linux GPUs). On large HiDPI monitors any
        // window-wide node exceeds 4096 device pixels and rendering fails with "Illegal texture dimensions".
        // The clamp is applied to the limit the GPU reports, so raising it never exceeds real hardware limits.
        // Must be set before the JavaFX toolkit starts; an explicit -Dprism.maxTextureSize still wins.
        if (System.getProperty("prism.maxTextureSize") == null) {
            System.setProperty("prism.maxTextureSize", "16384");
        }
        // macOS: a PDF double-clicked in Finder arrives as an "open documents" event during start-up, before
        // the window exists; the handler must be registered before the app finishes launching
        try {
            if (java.awt.Desktop.isDesktopSupported()
                    && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.APP_OPEN_FILE)) {
                java.awt.Desktop.getDesktop().setOpenFileHandler(e -> {
                    java.util.List<java.nio.file.Path> files = new java.util.ArrayList<>();
                    e.getFiles().forEach(f -> files.add(f.toPath()));
                    PdfxApp.openFromSystem(files);
                });
            }
            // macOS: Cmd+Q, Dock > Quit, log out and shut down ask first, like closing the window (unsaved
            // changes would otherwise be lost without a word)
            if (java.awt.Desktop.isDesktopSupported()
                    && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.APP_QUIT_HANDLER)) {
                java.awt.Desktop.getDesktop().setQuitHandler((e, response) -> PdfxApp.requestQuit(response));
            }
        } catch (RuntimeException | Error e) {
            // no desktop integration on this platform
        }
        // one PDFx per user: a second launch hands its files to the running window (not for test runs)
        if (System.getProperty("pdfx.snapshot") == null && !Boolean.getBoolean("pdfx.multiInstance")) {
            java.util.List<java.nio.file.Path> files = new java.util.ArrayList<>();
            for (String a : args) {
                if (!a.startsWith("-")) {
                    try {
                        files.add(java.nio.file.Path.of(a));
                    } catch (RuntimeException ignored) {
                        // not a path
                    }
                }
            }
            if (!SingleInstance.claim(files, PdfxApp::openFromSystem)) {
                return;
            }
        }
        Application.launch(PdfxApp.class, args);
    }
}
