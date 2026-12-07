package io.github.pdfx.core.geom;

/**
 * Immutable geometry snapshot of one page, safe to use from any thread.
 *
 * @param index      0-based page index
 * @param cropX      CropBox lower-left x (PDF user space)
 * @param cropY      CropBox lower-left y (PDF user space)
 * @param cropWidth  CropBox width in points
 * @param cropHeight CropBox height in points
 * @param rotation   normalized /Rotate (0, 90, 180, 270)
 * @param label      page label (e.g. "iv"), or the 1-based number
 */
public record PageInfo(int index, double cropX, double cropY, double cropWidth, double cropHeight, int rotation,
                       String label) {
}
