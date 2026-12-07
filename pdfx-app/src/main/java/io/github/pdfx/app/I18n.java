package io.github.pdfx.app;

import java.text.MessageFormat;
import java.util.Locale;
import java.util.MissingResourceException;
import java.util.ResourceBundle;

/** UI strings from {@code messages*.properties}; add {@code messages_xx.properties} to translate. */
public final class I18n {

    private static final ResourceBundle BUNDLE = load();

    private I18n() {
    }

    private static ResourceBundle load() {
        try {
            return ResourceBundle.getBundle("io.github.pdfx.app.messages", Locale.getDefault());
        } catch (MissingResourceException e) {
            return ResourceBundle.getBundle("io.github.pdfx.app.messages", Locale.ROOT);
        }
    }

    public static String t(String key) {
        try {
            String v = BUNDLE.getString(key);
            // the app's name is set once (app.name); every text uses it
            String name = appName();
            return name.equals("PDFx") || key.equals("app.name") ? v : v.replace("PDFx", name);
        } catch (MissingResourceException e) {
            return key;
        }
    }

    private static String appName;

    private static String appName() {
        if (appName == null) {
            appName = BUNDLE.containsKey("app.name") ? BUNDLE.getString("app.name").strip() : "PDFx";
            if (appName.isEmpty()) {
                appName = "PDFx";
            }
        }
        return appName;
    }

    public static String t(String key, Object... args) {
        return MessageFormat.format(t(key), args);
    }

    public static boolean has(String key) {
        return BUNDLE.containsKey(key);
    }
}
