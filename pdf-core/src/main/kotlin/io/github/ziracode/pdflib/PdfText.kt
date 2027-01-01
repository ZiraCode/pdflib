package io.github.ziracode.pdflib

/**
 * One line of text: characters sharing a baseline, in the order they appear in
 * the page's content. [text] has one char per UTF-16 unit, and every unit has
 * a box, so ranges of [text] can be highlighted with [rect].
 */
public class PdfTextLine internal constructor(
    /** The characters of the line, with synthetic spaces where the gaps are wide. */
    public val text: String,
    /** Box around the whole line, in displayed page coordinates. */
    public val bounds: PdfRect,
    private val boxes: FloatArray,
) {
    /**
     * Box around `text[start, end)` in displayed page coordinates, or null if
     * the range is empty or out of the line.
     */
    public fun rect(start: Int, end: Int): PdfRect? {
        val s = maxOf(0, start)
        val e = minOf(text.length, end)
        if (s >= e) return null
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var b = -Float.MAX_VALUE
        for (i in s until e) {
            val o = i * 4
            if (boxes[o] < l) l = boxes[o]
            if (boxes[o + 1] < t) t = boxes[o + 1]
            if (boxes[o + 2] > r) r = boxes[o + 2]
            if (boxes[o + 3] > b) b = boxes[o + 3]
        }
        return PdfRect(l.toDouble(), t.toDouble(), r.toDouble(), b.toDouble())
    }
}

/**
 * The text of one page. Empty (no lines) for pages without a text layer, such
 * as scans without OCR. Lines are in content-stream order, which for most
 * producers is reading order.
 */
public class PdfPageText internal constructor(
    /** Zero-based page index. */
    public val pageIndex: Int,
    /** The lines of the page, in content-stream order. */
    public val lines: List<PdfTextLine>,
) {
    /** All lines joined with `\n`. */
    public val text: String by lazy { lines.joinToString("\n") { it.text } }

    /** True if the page has no extractable text. */
    public val isEmpty: Boolean get() = lines.isEmpty()
}

/** A search result: where it is on the page and a bit of context. */
public data class PdfSearchHit(
    val pageIndex: Int,
    /** One box per line the match touches, in displayed page coordinates. */
    val rects: List<PdfRect>,
    /** The match with some text around it, on one line. */
    val snippet: String,
)
