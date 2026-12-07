package io.github.pdfx.app;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Keeps one running PDFx per user. Opening a PDF while PDFx runs (a double-click in Explorer, "Open with")
 * hands the file to the running window instead of starting a second program, so two windows never compete
 * for the same autosaved copies. On macOS the system already does this; the lock costs nothing there.
 */
final class SingleInstance {

    private static FileLock lock;
    private static FileChannel channel;

    private SingleInstance() {
    }

    private static Path dir() {
        return Path.of(System.getProperty("user.home"), ".pdfx");
    }

    /**
     * Becomes the running instance, or passes {@code files} to the one that runs.
     *
     * @return true if this process should start the app; false if the files were handed over (exit now)
     */
    static boolean claim(List<Path> files, Consumer<List<Path>> opener) {
        try {
            Files.createDirectories(dir());
            channel = FileChannel.open(dir().resolve("instance.lock"), StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE);
            lock = channel.tryLock();
        } catch (IOException | RuntimeException e) {
            return true; // cannot tell: just start
        }
        if (lock == null) {
            // another PDFx runs: send it the files
            if (handOver(files)) {
                return false;
            }
            return true; // it does not answer (starting or stuck): start anyway
        }
        listen(opener);
        return true;
    }

    private static boolean handOver(List<Path> files) {
        try {
            int port = Integer.parseInt(Files.readString(dir().resolve("instance.port")).strip());
            try (Socket s = new Socket(InetAddress.getLoopbackAddress(), port);
                 PrintWriter out = new PrintWriter(s.getOutputStream(), true, StandardCharsets.UTF_8)) {
                s.setSoTimeout(3000);
                out.println("PDFX-OPEN");
                for (Path p : files) {
                    out.println(p.toAbsolutePath());
                }
                out.println();
                return true;
            }
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static void listen(Consumer<List<Path>> opener) {
        try {
            ServerSocket server = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
            Files.writeString(dir().resolve("instance.port"), Integer.toString(server.getLocalPort()));
            Thread t = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket s = server.accept();
                         BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(),
                                 StandardCharsets.UTF_8))) {
                        s.setSoTimeout(3000);
                        if (!"PDFX-OPEN".equals(in.readLine())) {
                            continue; // not ours
                        }
                        List<Path> files = new ArrayList<>();
                        String line;
                        while ((line = in.readLine()) != null && !line.isEmpty()) {
                            try {
                                Path p = Path.of(line);
                                if (Files.isRegularFile(p)) {
                                    files.add(p);
                                }
                            } catch (RuntimeException ignored) {
                                // not a path
                            }
                        }
                        opener.accept(files);
                    } catch (IOException | RuntimeException e) {
                        // next connection
                    }
                }
            }, "pdfx-single-instance");
            t.setDaemon(true);
            t.start();
        } catch (IOException | RuntimeException e) {
            // other launches will start their own window
        }
    }
}
