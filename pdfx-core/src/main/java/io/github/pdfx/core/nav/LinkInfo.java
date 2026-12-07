package io.github.pdfx.core.nav;

import io.github.pdfx.core.geom.Box;

/**
 * A clickable link on a page.
 *
 * @param rect        area in PDF user space
 * @param destination internal target, or null
 * @param uri         external target, or null
 * @param namedAction NextPage / PrevPage / FirstPage / LastPage, or null
 */
public record LinkInfo(Box rect, Destination destination, String uri, String namedAction) {

    public String describe() {
        if (uri != null) {
            return uri;
        }
        if (destination != null) {
            return "Go to page " + (destination.pageIndex() + 1);
        }
        return namedAction;
    }
}
