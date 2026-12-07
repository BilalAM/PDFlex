package io.github.pdfx.app.tools;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Serializes freehand signature strokes. Points are normalized so that x is in [0, 1] and y in
 * [0, 1/aspect] (y downwards), i.e. relative to the signature's width.
 * Format: {@code aspect|x y x y ...;x y ...}.
 */
public final class SignatureCodec {

    public record Signature(double aspect, List<double[]> strokes) {
        public boolean isEmpty() {
            return strokes.isEmpty();
        }
    }

    private SignatureCodec() {
    }

    /** Normalizes raw strokes (any coordinates, y down) to the signature's bounding box. */
    public static Signature normalize(List<double[]> raw) {
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        for (double[] s : raw) {
            for (int i = 0; i + 1 < s.length; i += 2) {
                minX = Math.min(minX, s[i]);
                maxX = Math.max(maxX, s[i]);
                minY = Math.min(minY, s[i + 1]);
                maxY = Math.max(maxY, s[i + 1]);
            }
        }
        if (raw.isEmpty() || minX == Double.MAX_VALUE) {
            return new Signature(1, List.of());
        }
        double w = Math.max(1e-6, maxX - minX);
        double h = Math.max(1e-6, maxY - minY);
        List<double[]> out = new ArrayList<>();
        for (double[] s : raw) {
            if (s.length < 4) {
                continue;
            }
            double[] n = new double[s.length];
            for (int i = 0; i + 1 < s.length; i += 2) {
                n[i] = (s[i] - minX) / w;
                n[i + 1] = (s[i + 1] - minY) / w;
            }
            out.add(n);
        }
        return new Signature(w / h, out);
    }

    public static String encode(Signature sig) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.ROOT, "%.4f", sig.aspect())).append('|');
        for (int k = 0; k < sig.strokes().size(); k++) {
            if (k > 0) {
                sb.append(';');
            }
            double[] s = sig.strokes().get(k);
            for (int i = 0; i < s.length; i++) {
                if (i > 0) {
                    sb.append(' ');
                }
                sb.append(String.format(Locale.ROOT, "%.4f", s[i]));
            }
        }
        return sb.toString();
    }

    public static Signature decode(String text) {
        if (text == null || !text.contains("|")) {
            return new Signature(1, List.of());
        }
        try {
            int bar = text.indexOf('|');
            double aspect = Double.parseDouble(text.substring(0, bar));
            List<double[]> strokes = new ArrayList<>();
            String body = text.substring(bar + 1);
            if (!body.isBlank()) {
                for (String stroke : body.split(";")) {
                    String[] parts = stroke.trim().split("\\s+");
                    if (parts.length < 4 || parts.length % 2 != 0) {
                        continue;
                    }
                    double[] pts = new double[parts.length];
                    for (int i = 0; i < parts.length; i++) {
                        pts[i] = Double.parseDouble(parts[i]);
                    }
                    strokes.add(pts);
                }
            }
            return new Signature(aspect, strokes);
        } catch (NumberFormatException e) {
            return new Signature(1, List.of());
        }
    }
}
