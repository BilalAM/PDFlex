package io.github.pdfx.render;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.geom.PageGeometry;
import io.github.pdfx.core.geom.PageInfo;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Verifies that what PDFBox draws ends up exactly where {@link PageGeometry} says it is, for all page
 * and view rotations and with a CropBox that does not start at (0,0). This is the contract all overlays
 * (selection, annotations, form fields) rely on.
 */
class PageRendererTest {

    @TempDir
    Path dir;

    @ParameterizedTest
    @CsvSource({"0,0", "90,0", "180,0", "270,0", "0,90", "90,90", "0,180", "270,270", "90,180"})
    void markLandsWhereGeometrySays(int pageRotation, int viewRotation) throws Exception {
        Path file = dir.resolve("mark.pdf");
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(0, 0, 400, 300));
            page.setCropBox(new PDRectangle(50, 20, 300, 200)); // x 50..350, y 20..220
            page.setRotation(pageRotation);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.setNonStrokingColor(0f, 0f, 0f);
                cs.addRect(80, 150, 20, 20); // black square centered at (90, 160)
                cs.fill();
            }
            doc.save(file.toFile());
        }
        try (PdfSession session = PdfSession.open(file, null)) {
            PageInfo info = session.pages().get(0);
            double scale = 2.0;
            int[] size = PageRenderer.pageSizePx(info, scale, viewRotation);
            TileKey full = new TileKey(session.generation(), 0, 0, 2000, viewRotation, 0, 0, size[0], size[1]);
            RenderedImage img = PageRenderer.render(session, full, 0, null).get(10, TimeUnit.SECONDS);
            assertThat(img.width()).isEqualTo(size[0]);
            assertThat(img.height()).isEqualTo(size[1]);

            double[] c = PageGeometry.toDisplay(info, viewRotation, 90, 160);
            int px = (int) (c[0] * scale);
            int py = (int) (c[1] * scale);
            assertThat(isDark(img, px, py)).as("mark center at %d,%d", px, py).isTrue();
            // a point outside the mark must be white
            double[] o = PageGeometry.toDisplay(info, viewRotation, 300, 60);
            assertThat(isDark(img, (int) (o[0] * scale), (int) (o[1] * scale))).isFalse();

            // a tile containing the mark must match the full render
            int tx = Math.max(0, px - 30);
            int ty = Math.max(0, py - 30);
            TileKey tile = new TileKey(session.generation(), 0, 0, 2000, viewRotation, tx, ty, 64, 64);
            RenderedImage t = PageRenderer.render(session, tile, 0, null).get(10, TimeUnit.SECONDS);
            assertThat(isDark(t, px - tx, py - ty)).isTrue();
        }
    }

    private static boolean isDark(RenderedImage img, int x, int y) {
        int argb = img.argb()[y * img.width() + x];
        int r = (argb >> 16) & 0xFF;
        int g = (argb >> 8) & 0xFF;
        int b = argb & 0xFF;
        return r + g + b < 100;
    }
}
