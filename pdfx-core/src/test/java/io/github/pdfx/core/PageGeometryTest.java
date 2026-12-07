package io.github.pdfx.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.github.pdfx.core.geom.Box;
import io.github.pdfx.core.geom.PageGeometry;
import io.github.pdfx.core.geom.PageInfo;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PageGeometryTest {

    private static final PageInfo PAGE = new PageInfo(0, 30, 40, 600, 800, 0, "1");

    @ParameterizedTest
    @CsvSource({"0,0", "90,0", "180,0", "270,0", "0,90", "90,90", "270,180", "180,270"})
    void roundTrip(int pageRot, int viewRot) {
        PageInfo p = new PageInfo(0, 30, 40, 600, 800, pageRot, "1");
        for (double[] pt : new double[][] {{30, 40}, {630, 840}, {100, 500}, {329.5, 41}}) {
            double[] d = PageGeometry.toDisplay(p, viewRot, pt[0], pt[1]);
            assertThat(d[0]).isBetween(-1e-9, PageGeometry.displayWidth(p, viewRot) + 1e-9);
            assertThat(d[1]).isBetween(-1e-9, PageGeometry.displayHeight(p, viewRot) + 1e-9);
            double[] back = PageGeometry.toPdf(p, viewRot, d[0], d[1]);
            assertThat(back[0]).isCloseTo(pt[0], within(1e-9));
            assertThat(back[1]).isCloseTo(pt[1], within(1e-9));
        }
    }

    @ParameterizedTest
    @CsvSource({
        // rotation, expected display coordinates of PDF point (30+10, 40+20) = crop-relative (10, 20)
        "0, 10, 780",
        "90, 20, 10",
        "180, 590, 20",
        "270, 780, 590"
    })
    void knownMappings(int rot, double ex, double ey) {
        double[] d = PageGeometry.toDisplay(PAGE, rot, 40, 60);
        assertThat(d[0]).isCloseTo(ex, within(1e-9));
        assertThat(d[1]).isCloseTo(ey, within(1e-9));
    }

    @ParameterizedTest
    @CsvSource({"0", "90", "180", "270"})
    void sizesSwapForQuarterTurns(int rot) {
        boolean swap = rot == 90 || rot == 270;
        assertThat(PageGeometry.displayWidth(PAGE, rot)).isEqualTo(swap ? 800 : 600);
        assertThat(PageGeometry.displayHeight(PAGE, rot)).isEqualTo(swap ? 600 : 800);
        Box b = PageGeometry.toDisplay(PAGE, rot, new Box(30, 40, 630, 840));
        assertThat(b.width()).isEqualTo(swap ? 800 : 600);
    }
}
