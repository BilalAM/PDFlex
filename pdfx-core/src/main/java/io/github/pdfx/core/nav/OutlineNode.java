package io.github.pdfx.core.nav;

import java.util.List;

/**
 * Immutable bookmark tree node.
 *
 * @param path        child indices from the outline root; identifies the item for edit operations
 * @param destination may be null when the bookmark has no (resolvable) internal target
 * @param uri         external URI target, or null
 */
public record OutlineNode(String title, Destination destination, String uri, boolean open, List<Integer> path,
                          List<OutlineNode> children) {
}
