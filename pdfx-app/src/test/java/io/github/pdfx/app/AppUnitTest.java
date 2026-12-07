package io.github.pdfx.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.github.pdfx.app.tools.SignatureCodec;
import io.github.pdfx.app.viewer.PageLayout;
import io.github.pdfx.core.geom.PageInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.kordamp.ikonli.materialdesign2.MaterialDesignA;

class AppUnitTest {

    /** An unknown icon literal throws at runtime when the UI is built, so verify all of them. */
    @Test
    void allIconLiteralsResolve() {
        var handler = new org.kordamp.ikonli.materialdesign2.MaterialDesignAIkonHandler();
        assertThat(MaterialDesignA.values()).isNotEmpty();
        for (String literal : Icons.ALL) {
            assertThatCode(() -> resolve(literal)).as(literal).doesNotThrowAnyException();
        }
        assertThat(handler).isNotNull();
    }

    private static void resolve(String literal) throws Exception {
        char c = literal.charAt(4);
        String cls = "org.kordamp.ikonli.materialdesign2.MaterialDesign" + Character.toUpperCase(c);
        Class<?> type = Class.forName(cls);
        Object found = type.getMethod("findByDescription", String.class).invoke(null, literal);
        if (found == null) {
            throw new IllegalArgumentException("unknown icon " + literal);
        }
    }

    @Test
    void everyUsedMessageKeyExists() throws Exception {
        Properties p = new Properties();
        try (var in = I18n.class.getResourceAsStream("messages.properties")) {
            p.load(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
        }
        List<String> missing = new ArrayList<>();
        java.nio.file.Path src = java.nio.file.Path.of("src/main/java");
        var pattern = java.util.regex.Pattern.compile("(?:I18n\\.t|new AppAction|doc)\\(\"([a-zA-Z0-9_.]+)\"");
        try (var files = java.nio.file.Files.walk(src)) {
            for (var f : files.filter(x -> x.toString().endsWith(".java")).toList()) {
                var m = pattern.matcher(java.nio.file.Files.readString(f));
                while (m.find()) {
                    if (!m.group(1).endsWith(".") && !p.containsKey(m.group(1))) {
                        missing.add(m.group(1) + " (" + f.getFileName() + ")");
                    }
                }
            }
        }
        for (var k : io.github.pdfx.app.tools.ToolKind.values()) {
            if (!p.containsKey(k.textKey())) {
                missing.add(k.textKey());
            }
        }
        for (var m : PageLayout.Mode.values()) {
            if (!p.containsKey("layout." + m.name())) {
                missing.add("layout." + m.name());
            }
        }
        assertThat(missing).isEmpty();
    }

    @Test
    void layoutCentersAndStacksPages() {
        List<PageInfo> pages = List.of(new PageInfo(0, 0, 0, 600, 800, 0, "1"),
                new PageInfo(1, 0, 0, 600, 800, 90, "2"), new PageInfo(2, 0, 0, 600, 800, 0, "3"));
        PageLayout l = PageLayout.compute(pages, 1.0, 0, PageLayout.Mode.CONTINUOUS, 1000, 0);
        double s = PageLayout.PX_PER_PT;
        assertThat(l.rect(0).getWidth()).isEqualTo(Math.round(600 * s));
        assertThat(l.rect(1).getWidth()).isEqualTo(Math.round(800 * s)); // rotated page is landscape
        assertThat(l.rect(1).getMinY()).isGreaterThan(l.rect(0).getMaxY());
        assertThat(l.pagesIn(l.rect(1).getMinY() + 5, l.rect(1).getMinY() + 10)).containsExactly(1);
        PageLayout two = PageLayout.compute(pages, 1.0, 0, PageLayout.Mode.BOOK, 1000, 0);
        assertThat(two.rows()).hasSize(2); // cover, then pages 2+3 side by side
        assertThat(two.rect(1).getMinY()).isEqualTo(two.rect(2).getMinY(), org.assertj.core.api.Assertions.within(200.0));
        PageLayout single = PageLayout.compute(pages, 1.0, 0, PageLayout.Mode.SINGLE_PAGE, 1000, 2);
        assertThat(single.rect(0)).isNull();
        assertThat(single.rect(2)).isNotNull();
        double fit = PageLayout.fitWidthZoom(pages, 0, 0, PageLayout.Mode.CONTINUOUS, 1000);
        assertThat(600 * s * fit).isCloseTo(1000 - 2 * PageLayout.SIDE_MARGIN, org.assertj.core.api.Assertions.within(0.01));
    }

    @Test
    void signatureCodecRoundTrip() {
        SignatureCodec.Signature sig = SignatureCodec.normalize(List.of(new double[] {10, 10, 110, 60},
                new double[] {20, 50, 60, 20}));
        assertThat(sig.aspect()).isEqualTo(2.0, org.assertj.core.api.Assertions.within(1e-9));
        SignatureCodec.Signature back = SignatureCodec.decode(SignatureCodec.encode(sig));
        assertThat(back.strokes()).hasSize(2);
        assertThat(back.strokes().get(0)[2]).isEqualTo(1.0, org.assertj.core.api.Assertions.within(1e-3));
        assertThat(SignatureCodec.decode("garbage").isEmpty()).isTrue();
    }

    /**
     * new Spinner<>(int, int, int, int) creates an Integer spinner even when declared Spinner<Double>;
     * reading its value as a Double then fails (this crashed the Header & Footer dialog).
     */
    @Test
    void doubleSpinnersAreNotBuiltFromIntegers() throws Exception {
        java.util.regex.Pattern bad = java.util.regex.Pattern.compile(
                "Spinner<Double>\\s+\\w+\\s*=\\s*new Spinner<>\\(\\s*-?\\d+\\s*,\\s*-?\\d+\\s*,\\s*-?\\d+\\s*(,\\s*-?\\d+\\s*)?\\)");
        java.util.List<String> offenders = new java.util.ArrayList<>();
        try (var files = java.nio.file.Files.walk(java.nio.file.Path.of("src/main/java"))) {
            for (var f : files.filter(x -> x.toString().endsWith(".java")).toList()) {
                String src = java.nio.file.Files.readString(f);
                var m = bad.matcher(src);
                while (m.find()) {
                    offenders.add(f.getFileName() + ": " + m.group());
                }
            }
        }
        assertThat(offenders).isEmpty();
    }
}
