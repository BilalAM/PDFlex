package io.github.pdfx.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

/** User preferences stored with {@link java.util.prefs.Preferences}. */
public final class AppPrefs {

    private static final int MAX_RECENT = 40;
    private static final Preferences P = Preferences.userRoot().node("io/github/pdfx");
    private static final Preferences VIEW = P.node("view-state");

    private AppPrefs() {
    }

    public static String author() {
        return P.get("author", System.getProperty("user.name", ""));
    }

    public static void setAuthor(String v) {
        P.put("author", v == null ? "" : v);
    }

    /** The window's last x, y, width, height, or null. */
    public static double[] windowBounds() {
        String v = P.get("windowBounds", null);
        if (v == null) {
            return null;
        }
        try {
            String[] p = v.split(",");
            double[] out = new double[4];
            for (int i = 0; i < 4; i++) {
                out[i] = Double.parseDouble(p[i]);
            }
            return out[2] >= 400 && out[3] >= 300 ? out : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static void setWindowBounds(double x, double y, double w, double h) {
        P.put("windowBounds", x + "," + y + "," + w + "," + h);
    }

    public static boolean windowMaximized() {
        return P.getBoolean("windowMaximized", false);
    }

    public static void setWindowMaximized(boolean v) {
        P.putBoolean("windowMaximized", v);
    }

    /** Size of the app's text: 0 normal, 1 large, 2 extra large. */
    public static int textSize() {
        return Math.max(0, Math.min(2, P.getInt("textSize", 0)));
    }

    public static void setTextSize(int v) {
        P.putInt("textSize", v);
    }

    public static boolean darkTheme() {
        return P.getBoolean("darkTheme", false);
    }

    public static void setDarkTheme(boolean v) {
        P.putBoolean("darkTheme", v);
    }

    public static String defaultZoom() {
        return P.get("defaultZoom", "FIT_WIDTH");
    }

    public static void setDefaultZoom(String v) {
        P.put("defaultZoom", v);
    }

    public static String defaultLayout() {
        return P.get("defaultLayout", "CONTINUOUS");
    }

    public static void setDefaultLayout(String v) {
        P.put("defaultLayout", v);
    }

    public static boolean highlightFields() {
        return P.getBoolean("highlightFields", true);
    }

    public static void setHighlightFields(boolean v) {
        P.putBoolean("highlightFields", v);
    }

    public static boolean restoreViewState() {
        return P.getBoolean("restoreViewState", true);
    }

    public static void setRestoreViewState(boolean v) {
        P.putBoolean("restoreViewState", v);
    }

    public static int cacheMegabytes() {
        return Math.max(64, P.getInt("cacheMB", 384));
    }

    public static void setCacheMegabytes(int mb) {
        P.putInt("cacheMB", mb);
    }

    /** "RIGHT" (default) or "LEFT": where the side panel rail is shown. */
    public static boolean panelsOnLeft() {
        return "LEFT".equals(P.get("panelSide", "RIGHT"));
    }

    public static void setPanelsOnLeft(boolean left) {
        P.put("panelSide", left ? "LEFT" : "RIGHT");
    }

    public static double sidePanelWidth() {
        return Math.max(180, Math.min(700, P.getDouble("sidePanelWidth", 280)));
    }

    public static void setSidePanelWidth(double w) {
        P.putDouble("sidePanelWidth", w);
    }

    public static boolean toolsPanelVisible() {
        return P.getBoolean("toolsPanel", true);
    }

    public static void setToolsPanelVisible(boolean v) {
        P.putBoolean("toolsPanel", v);
    }

    public static double toolsPanelWidth() {
        return Math.max(200, Math.min(500, P.getDouble("toolsPanelWidth", 270)));
    }

    public static void setToolsPanelWidth(double w) {
        P.putDouble("toolsPanelWidth", w);
    }

    /** Category keys of the Tools panel sections that are open. */
    public static java.util.Set<String> expandedToolSections() {
        String v = P.get("toolSections", "cat.edit,cat.comment");
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        for (String s : v.split(",")) {
            if (!s.isBlank()) {
                out.add(s.strip());
            }
        }
        return out;
    }

    public static void setExpandedToolSections(java.util.Collection<String> keys) {
        P.put("toolSections", String.join(",", keys));
    }

    /** Tools shown on the floating quick-action bar. */
    public static java.util.List<io.github.pdfx.app.tools.ToolKind> quickTools(
            java.util.List<io.github.pdfx.app.tools.ToolKind> defaults) {
        String v = P.get("quickTools", null);
        if (v == null || v.isBlank()) {
            return defaults;
        }
        java.util.List<io.github.pdfx.app.tools.ToolKind> out = new java.util.ArrayList<>();
        for (String s : v.split(",")) {
            try {
                out.add(io.github.pdfx.app.tools.ToolKind.valueOf(s.strip()));
            } catch (IllegalArgumentException ignored) {
                // a tool that no longer exists
            }
        }
        if (!out.contains(io.github.pdfx.app.tools.ToolKind.SELECT)) {
            out.add(0, io.github.pdfx.app.tools.ToolKind.SELECT);
        }
        return out;
    }

    public static void setQuickTools(java.util.List<io.github.pdfx.app.tools.ToolKind> tools) {
        P.put("quickTools", String.join(",", tools.stream().map(Enum::name).toList()));
    }

    public static boolean autosave() {
        return P.getBoolean("autosave", true);
    }

    public static void setAutosave(boolean v) {
        P.putBoolean("autosave", v);
    }

    public static Path lastDirectory() {
        String d = P.get("lastDir", System.getProperty("user.home"));
        Path p = Path.of(d);
        return Files.isDirectory(p) ? p : Path.of(System.getProperty("user.home"));
    }

    public static void setLastDirectory(Path dir) {
        if (dir != null) {
            P.put("lastDir", dir.toString());
        }
    }

    /** Saved freehand signature, serialized as "x,y x,y|x,y ..." in a 0..1 normalized box. */
    public static String signature() {
        return P.get("signature", "");
    }

    public static void setSignature(String s) {
        P.put("signature", s == null ? "" : s);
    }

    /** A recently opened file and when it was last opened (epoch millis, 0 if unknown). */
    public record Recent(Path path, long openedAt) {
    }

    /** Most recent first. Stored as lines of "path<TAB>millis" (older versions stored the path only). */
    public static List<Recent> recentEntries() {
        List<Recent> out = new ArrayList<>();
        for (String line : P.get("recent", "").split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            int tab = line.lastIndexOf('\t');
            long at = 0;
            String path = line;
            if (tab > 0) {
                try {
                    at = Long.parseLong(line.substring(tab + 1).strip());
                    path = line.substring(0, tab);
                } catch (NumberFormatException ignored) {
                    path = line;
                }
            }
            try {
                out.add(new Recent(Path.of(path), at));
            } catch (RuntimeException ignored) {
                // invalid path from another OS
            }
        }
        return out;
    }

    public static List<Path> recentFiles() {
        List<Path> out = new ArrayList<>();
        for (Recent r : recentEntries()) {
            out.add(r.path());
        }
        return out;
    }

    public static void addRecent(Path file) {
        Path abs = file.toAbsolutePath();
        List<Recent> list = recentEntries();
        list.removeIf(r -> r.path().equals(abs));
        list.add(0, new Recent(abs, System.currentTimeMillis()));
        storeRecent(list);
    }

    public static void removeRecent(Path file) {
        List<Recent> list = recentEntries();
        list.removeIf(r -> r.path().equals(file));
        storeRecent(list);
    }

    private static void storeRecent(List<Recent> list) {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (Recent r : list) {
            String line = r.path() + "\t" + r.openedAt() + "\n";
            // Preferences values are limited to 8 KB
            if (n++ >= MAX_RECENT || sb.length() + line.length() > 8000) {
                break;
            }
            sb.append(line);
        }
        P.put("recent", sb.toString());
    }

    public static void clearRecent() {
        P.put("recent", "");
    }

    public static java.util.Set<Path> starred() {
        java.util.Set<Path> out = new java.util.LinkedHashSet<>();
        for (String s : P.get("starred", "").split("\n")) {
            if (!s.isBlank()) {
                try {
                    out.add(Path.of(s));
                } catch (RuntimeException ignored) {
                    // invalid path
                }
            }
        }
        return out;
    }

    public static boolean isStarred(Path p) {
        return starred().contains(p.toAbsolutePath());
    }

    public static void setStarred(Path p, boolean star) {
        java.util.Set<Path> set = starred();
        if (star) {
            set.add(p.toAbsolutePath());
        } else {
            set.remove(p.toAbsolutePath());
        }
        StringBuilder sb = new StringBuilder();
        for (Path x : set) {
            if (sb.length() + x.toString().length() > 7900) {
                break;
            }
            sb.append(x).append('\n');
        }
        P.put("starred", sb.toString());
    }

    /** Per-file "page;zoom;zoomMode" so documents reopen where the user left off. */
    public static String viewState(Path file) {
        return VIEW.get(key(file), null);
    }

    public static void setViewState(Path file, String state) {
        VIEW.put(key(file), state);
        try {
            if (VIEW.keys().length > 300) {
                VIEW.clear(); // simple bound; losing old positions is harmless
                VIEW.put(key(file), state);
            }
        } catch (BackingStoreException ignored) {
            // not critical
        }
    }

    private static String key(Path file) {
        // Preferences keys are limited to 80 chars
        String s = file.toAbsolutePath().toString();
        return Integer.toHexString(s.hashCode()) + "-" + Integer.toHexString(s.length());
    }

    public static void flush() {
        try {
            P.flush();
        } catch (BackingStoreException ignored) {
            // not critical
        }
    }
}
