package io.github.ziracode.pdflib.view

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import io.github.ziracode.pdflib.PdfDocument
import io.github.ziracode.pdflib.PdfLink
import io.github.ziracode.pdflib.PdfPageText

/**
 * Page provider for [PdfView]. All calls run on the serial executor passed to
 * [PdfView.bind]. Positions use displayed page points, with the origin at the top left.
 */
public interface PdfViewSource {
    /** Paints the complete zero-based page into the supplied bitmap. */
    public fun render(index: Int, bitmap: Bitmap)

    /** Tappable regions. The view forwards actions to the host without executing them. */
    public fun links(index: Int): List<PdfLink> = emptyList()

    /** Text for selection on long press. Return null to disable copying. */
    public fun text(index: Int): PdfPageText? = null
}

/**
 * Pairs a system renderer and a pdflib document opened on the same file.
 * Construct on the rendering thread. The caller owns both and closes them
 * on that thread after unbinding the view. Omit [document] for drawing alone.
 */
public class PdfRendererSource(
    private val renderer: PdfRenderer,
    private val document: PdfDocument? = null,
) : PdfViewSource {
    init {
        require(renderer.pageCount in 1..100_000)
        require(document == null || document.pageCount == renderer.pageCount)
    }

    /** Displayed widths and heights in points, in page order. */
    public val pageSizes: List<Pair<Int, Int>> = List(renderer.pageCount) { index ->
        renderer.openPage(index).use { it.width.coerceAtLeast(1) to it.height.coerceAtLeast(1) }
    }

    override fun render(index: Int, bitmap: Bitmap) {
        bitmap.eraseColor(Color.WHITE)
        renderer.openPage(index).use {
            it.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        }
    }

    override fun links(index: Int): List<PdfLink> = document?.links(index).orEmpty()

    override fun text(index: Int): PdfPageText? = document?.text(index)
}
