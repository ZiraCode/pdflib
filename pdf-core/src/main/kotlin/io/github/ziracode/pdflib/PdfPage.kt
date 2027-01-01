package io.github.ziracode.pdflib

/**
 * A rectangle in PDF user space (origin bottom-left, y up), in points
 * (1/72 inch), always normalized so that `left <= right` and `bottom <= top`.
 */
public data class PdfBox(
    val left: Double,
    val bottom: Double,
    val right: Double,
    val top: Double,
) {
    /** Horizontal extent. */
    public val width: Double get() = right - left

    /** Vertical extent. */
    public val height: Double get() = top - bottom
}

/** A size in points (1/72 inch). */
public data class PdfSize(val width: Double, val height: Double)

/** One page of a [PdfDocument]. Cheap to create; holds no decoded content. */
public class PdfPage internal constructor(
    /** Zero-based page index. */
    public val index: Int,
    /** The page's MediaBox (inherited if needed), in PDF user space. */
    public val mediaBox: PdfBox,
    /** The visible region: CropBox clipped to [mediaBox], in PDF user space. */
    public val cropBox: PdfBox,
    /** Clockwise display rotation in degrees: 0, 90, 180 or 270. */
    public val rotation: Int,
) {
    /**
     * Displayed size in points: the [cropBox] size with [rotation] applied
     * (width and height swap for 90 and 270).
     */
    public val size: PdfSize =
        if (rotation == 90 || rotation == 270) PdfSize(cropBox.height, cropBox.width)
        else PdfSize(cropBox.width, cropBox.height)

    /** Maps a point in PDF user space to displayed page coordinates (origin top-left, y down). */
    internal fun display(px: Double, py: Double): Pair<Double, Double> {
        val x = px - cropBox.left
        val y = cropBox.top - py
        val w = cropBox.width
        val h = cropBox.height
        return when (rotation) {
            90 -> Pair(h - y, x)
            180 -> Pair(w - x, h - y)
            270 -> Pair(y, w - x)
            else -> Pair(x, y)
        }
    }

    /** Maps a rectangle in PDF user space to displayed page coordinates, normalized. */
    internal fun displayRect(b: PdfBox): PdfRect {
        val (x1, y1) = display(b.left, b.bottom)
        val (x2, y2) = display(b.right, b.top)
        return PdfRect(minOf(x1, x2), minOf(y1, y2), maxOf(x1, x2), maxOf(y1, y2))
    }
}
