package io.github.ziracode.pdflib.view

import io.github.ziracode.pdflib.PdfDestination
import io.github.ziracode.pdflib.PdfPageText

/** Preserve explicit section anchors and fill missing coordinates from visible text. */
internal data class PageTarget(val x: Double, val y: Double) {
    companion object {
        fun resolve(destination: PdfDestination, size: Pair<Int, Int>, text: PdfPageText?): PageTarget {
            val width = size.first.toDouble()
            val height = size.second.toDouble()
            val x = destination.x?.takeIf { it > 0 && it < width }
            val y = destination.y?.takeIf { it > 0 && it < height }
            val first = text?.lines?.asSequence()?.filter {
                val box = it.bounds
                box.left in 0.0..width && box.top in 0.0..height && box.bottom > (y ?: 0.0) &&
                    it.text.isNotBlank()
            }?.minWithOrNull(compareBy({ it.bounds.top }, { it.bounds.left }))?.bounds
            return PageTarget(x ?: first?.left ?: 0.0, y ?: first?.top ?: 0.0)
        }
    }
}
