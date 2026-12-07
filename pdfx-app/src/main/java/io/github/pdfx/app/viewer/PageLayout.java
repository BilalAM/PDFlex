package io.github.pdfx.app.viewer;

import io.github.pdfx.core.geom.PageGeometry;
import io.github.pdfx.core.geom.PageInfo;
import java.util.ArrayList;
import java.util.List;
import javafx.geometry.Rectangle2D;

/**
 * Computes where each page goes in the scrollable content, in logical pixels. Pure and testable.
 */
public final class PageLayout {

    public enum Mode {
        SINGLE_PAGE(false, 1, false),
        CONTINUOUS(true, 1, false),
        TWO_UP(false, 2, false),
        TWO_UP_CONTINUOUS(true, 2, false),
        BOOK(true, 2, true);

        final boolean continuous;
        final int perRow;
        final boolean coverPage;

        Mode(boolean continuous, int perRow, boolean coverPage) {
            this.continuous = continuous;
            this.perRow = perRow;
            this.coverPage = coverPage;
        }

        public boolean continuous() {
            return continuous;
        }
    }

    /** Logical pixels per PDF point at 100% zoom (PDF.js / Acrobat-on-Windows convention: 96 dpi). */
    public static final double PX_PER_PT = 96.0 / 72.0;
    public static final double MARGIN = 16;
    /** Space left and right of the pages; leaves room for the floating quick-action bar. */
    public static final double SIDE_MARGIN = 64;
    public static final double GAP = 12;
    public static final double HGAP = 8;

    private final Rectangle2D[] rects;
    private final int[] rowOf;
    private final List<int[]> rows;
    private final double width;
    private final double height;
    private final double pxPerPt;

    private PageLayout(Rectangle2D[] rects, int[] rowOf, List<int[]> rows, double width, double height,
                       double pxPerPt) {
        this.rects = rects;
        this.rowOf = rowOf;
        this.rows = rows;
        this.width = width;
        this.height = height;
        this.pxPerPt = pxPerPt;
    }

    /** Groups pages into rows (spreads) for the mode. */
    public static List<int[]> rows(int pageCount, Mode mode) {
        List<int[]> rows = new ArrayList<>();
        int i = 0;
        if (mode.coverPage && pageCount > 0) {
            rows.add(new int[] {0});
            i = 1;
        }
        while (i < pageCount) {
            if (mode.perRow == 2 && i + 1 < pageCount) {
                rows.add(new int[] {i, i + 1});
                i += 2;
            } else {
                rows.add(new int[] {i});
                i++;
            }
        }
        return rows;
    }

    /**
     * @param currentPage used by non-continuous modes: only its row is laid out
     */
    public static PageLayout compute(List<PageInfo> pages, double zoom, int viewRotation, Mode mode,
                                     double viewportWidth, int currentPage) {
        int n = pages.size();
        double s = zoom * PX_PER_PT;
        Rectangle2D[] rects = new Rectangle2D[n];
        int[] rowOf = new int[n];
        List<int[]> rows = rows(n, mode);
        for (int r = 0; r < rows.size(); r++) {
            for (int p : rows.get(r)) {
                rowOf[p] = r;
            }
        }
        List<int[]> laidOut = rows;
        if (!mode.continuous && n > 0) {
            int cur = Math.max(0, Math.min(currentPage, n - 1));
            laidOut = List.of(rows.get(rowOf[cur]));
        }
        double maxRowWidth = 0;
        for (int[] row : laidOut) {
            maxRowWidth = Math.max(maxRowWidth, rowWidth(pages, row, s, viewRotation));
        }
        double contentWidth = Math.max(viewportWidth, maxRowWidth + 2 * MARGIN);
        double y = MARGIN;
        for (int[] row : laidOut) {
            double rw = rowWidth(pages, row, s, viewRotation);
            double rh = 0;
            for (int p : row) {
                rh = Math.max(rh, PageGeometry.displayHeight(pages.get(p), viewRotation) * s);
            }
            double x = Math.floor((contentWidth - rw) / 2);
            for (int p : row) {
                double w = PageGeometry.displayWidth(pages.get(p), viewRotation) * s;
                double h = PageGeometry.displayHeight(pages.get(p), viewRotation) * s;
                rects[p] = new Rectangle2D(Math.round(x), Math.round(y + (rh - h) / 2), Math.round(w), Math.round(h));
                x += w + HGAP;
            }
            y += rh + GAP;
        }
        double contentHeight = laidOut.isEmpty() ? 2 * MARGIN : y - GAP + MARGIN;
        return new PageLayout(rects, rowOf, rows, contentWidth, contentHeight, s);
    }

    private static double rowWidth(List<PageInfo> pages, int[] row, double s, int rot) {
        double w = 0;
        for (int p : row) {
            w += PageGeometry.displayWidth(pages.get(p), rot) * s;
        }
        return w + HGAP * (row.length - 1);
    }

    /** Zoom that fits the row of {@code page} to the available width. */
    public static double fitWidthZoom(List<PageInfo> pages, int page, int rot, Mode mode, double availWidth) {
        int[] row = rowContaining(pages.size(), mode, page);
        double w = 0;
        for (int p : row) {
            w += PageGeometry.displayWidth(pages.get(p), rot);
        }
        double avail = availWidth - 2 * SIDE_MARGIN - HGAP * (row.length - 1);
        return Math.max(0.05, avail / (w * PX_PER_PT));
    }

    /** Zoom that fits the whole row of {@code page} into the viewport. */
    public static double fitPageZoom(List<PageInfo> pages, int page, int rot, Mode mode, double availWidth,
                                     double availHeight) {
        int[] row = rowContaining(pages.size(), mode, page);
        double h = 0;
        for (int p : row) {
            h = Math.max(h, PageGeometry.displayHeight(pages.get(p), rot));
        }
        double byHeight = (availHeight - 2 * MARGIN) / (h * PX_PER_PT);
        return Math.max(0.05, Math.min(fitWidthZoom(pages, page, rot, mode, availWidth), byHeight));
    }

    private static int[] rowContaining(int count, Mode mode, int page) {
        for (int[] row : rows(count, mode)) {
            for (int p : row) {
                if (p == page) {
                    return row;
                }
            }
        }
        return new int[] {Math.max(0, page)};
    }

    /** Rectangle of the page or null if it is not part of the current layout (non-continuous modes). */
    public Rectangle2D rect(int page) {
        return page >= 0 && page < rects.length ? rects[page] : null;
    }

    public int pageCount() {
        return rects.length;
    }

    public double width() {
        return width;
    }

    public double height() {
        return height;
    }

    public double pxPerPt() {
        return pxPerPt;
    }

    public List<int[]> rows() {
        return rows;
    }

    public int rowOf(int page) {
        return rowOf[page];
    }

    /** First page of the row before/after the row of {@code page}, or -1. */
    public int neighbourRowStart(int page, int direction) {
        int r = rowOf[page] + direction;
        return r >= 0 && r < rows.size() ? rows.get(r)[0] : -1;
    }

    /** Pages whose rectangle intersects [top, bottom]. */
    public List<Integer> pagesIn(double top, double bottom) {
        List<Integer> out = new ArrayList<>();
        // rectangles are sorted by y in row order: binary search the first row ending below `top`
        int lo = 0;
        int hi = rects.length - 1;
        int start = rects.length;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            Rectangle2D r = rects[mid];
            if (r == null) {
                // non-continuous mode: only few pages have rects, fall back to a scan
                start = 0;
                break;
            }
            if (r.getMaxY() >= top) {
                start = mid;
                hi = mid - 1;
            } else {
                lo = mid + 1;
            }
        }
        // step back over pages in the same row (two-up rows can have the shorter page first)
        while (start > 0 && start < rects.length && rects[start - 1] != null && rects[start - 1].getMaxY() >= top) {
            start--;
        }
        for (int i = start; i < rects.length; i++) {
            Rectangle2D r = rects[i];
            if (r == null) {
                continue;
            }
            if (r.getMinY() > bottom) {
                if (r.getMinY() - bottom > 2 * GAP + r.getHeight()) {
                    break;
                }
                continue;
            }
            if (r.getMaxY() >= top) {
                out.add(i);
            }
        }
        return out;
    }
}
