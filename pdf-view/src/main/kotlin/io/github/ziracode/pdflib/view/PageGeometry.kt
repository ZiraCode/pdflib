package io.github.ziracode.pdflib.view

import kotlin.math.min
import kotlin.math.sqrt

/** Keep even very tall or narrow pages inside the view and bitmap budgets. */
internal class PageGeometry(width: Int, points: Pair<Int, Int>) {
    val height = (width.toLong() * points.second / points.first).coerceIn(1, 0x00ffffff).toInt()
    private val scale = minOf(1.0, sqrt(6_000_000.0 / width / height), 4096.0 / maxOf(width, height))
    val bitmapWidth = (width * scale).toInt().coerceAtLeast(1)
    val bitmapHeight = (height * scale).toInt().coerceIn(1, min(4096, 6_000_000 / bitmapWidth))
}
