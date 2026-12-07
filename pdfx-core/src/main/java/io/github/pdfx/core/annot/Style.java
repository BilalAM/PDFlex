package io.github.pdfx.core.annot;

/**
 * Visual properties for new annotations.
 *
 * @param rgb       stroke / markup color, components 0..1
 * @param fill      interior color for shapes, or null for none
 * @param opacity   0..1
 * @param lineWidth points
 * @param fontSize  points, for text boxes
 */
public record Style(float[] rgb, float[] fill, float opacity, float lineWidth, float fontSize) {

    public static final Style DEFAULT = new Style(new float[] {1f, 0.85f, 0f}, null, 1f, 1.5f, 12f);

    public Style withColor(float[] c) {
        return new Style(c, fill, opacity, lineWidth, fontSize);
    }
}
