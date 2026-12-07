package io.github.pdfx.core.nav;

/**
 * A resolved location inside the document.
 *
 * @param pageIndex 0-based page
 * @param left      PDF user-space x to scroll to, or NaN
 * @param top       PDF user-space y of the top edge to scroll to, or NaN for "top of page"
 */
public record Destination(int pageIndex, double left, double top) {

    public static Destination page(int pageIndex) {
        return new Destination(pageIndex, Double.NaN, Double.NaN);
    }
}
