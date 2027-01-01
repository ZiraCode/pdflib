package io.github.ziracode.pdflib.view

import io.github.ziracode.pdflib.PdfPageText
import io.github.ziracode.pdflib.PdfRect

/** Content-stream order is also the order in which the selected text is copied. */
internal class TextSelection private constructor(
    private val page: PdfPageText,
    private val anchor: Position,
    private val wordEnd: Int,
) {
    enum class Handle { START, END }

    private data class Position(val line: Int, val offset: Int) : Comparable<Position> {
        override fun compareTo(other: Position) =
            if (line == other.line) offset.compareTo(other.offset) else line.compareTo(other.line)
    }

    private var start = anchor
    private var end = anchor.copy(offset = wordEnd)

    private fun Position.after(): Position =
        copy(offset = page.lines[line].text.offsetByCodePoints(offset, 1))

    private fun Position.before(): Position =
        copy(offset = page.lines[line].text.offsetByCodePoints(offset, -1))

    fun extend(x: Double, y: Double) {
        val p = nearest(page, x, y, false) ?: return
        start = minOf(p, anchor)
        end = maxOf(p.after(), anchor.copy(offset = wordEnd))
    }

    /** The opposite end stays fixed. Keep at least one complete code point. */
    fun move(handle: Handle, x: Double, y: Double) {
        val p = nearest(page, x, y, false) ?: return
        when (handle) {
            Handle.START -> start = minOf(p, end.before())
            Handle.END -> end = maxOf(p.after(), start.after())
        }
    }

    fun endpoint(handle: Handle): PdfRect {
        val p = if (handle == Handle.START) start else end.before()
        return checkNotNull(page.lines[p.line].rect(p.offset, p.after().offset))
    }

    private fun range(i: Int): IntRange {
        val left = if (i == start.line) start.offset else 0
        val right = if (i == end.line) end.offset else page.lines[i].text.length
        return left until right
    }

    fun rectangles(): List<PdfRect> = (start.line..end.line).mapNotNull { i ->
        val span = range(i)
        page.lines[i].rect(span.first, span.last + 1)
    }

    fun text(): String = (start.line..end.line).joinToString("\n") { page.lines[it].text.substring(range(it)) }

    companion object {
        // Limit the work per drag event and the size of clipboard transactions.
        private const val MAX_CHARS = 100_000
        private const val MAX_LINES = 4_000

        fun at(page: PdfPageText, x: Double, y: Double): TextSelection? {
            if (page.lines.size > MAX_LINES || page.lines.sumOf { it.text.length.toLong() } > MAX_CHARS) return null
            val hit = nearest(page, x, y, true) ?: return null
            val text = page.lines[hit.line].text
            var from = hit.offset
            var to = text.offsetByCodePoints(from, 1)
            if (text[from].isWhitespace()) return null
            if (text[from].isLetterOrDigit()) {
                while (from > 0 && text[from - 1].isLetterOrDigit()) from--
                while (to < text.length && text[to].isLetterOrDigit()) to++
            }
            return TextSelection(page, hit.copy(offset = from), to)
        }

        private fun nearest(page: PdfPageText, x: Double, y: Double, exact: Boolean): Position? {
            fun distance(r: PdfRect): Double {
                val dx = maxOf(0.0, r.left - x, x - r.right)
                val dy = maxOf(0.0, r.top - y, y - r.bottom)
                return dx * dx + dy * dy
            }
            val i = page.lines.indices.minByOrNull { distance(page.lines[it].bounds) } ?: return null
            val line = page.lines[i]
            if (exact && distance(line.bounds) > 4.0) return null
            var best = Double.POSITIVE_INFINITY
            var offset = -1
            for (j in line.text.indices) {
                val box = line.rect(j, j + 1) ?: continue
                val d = distance(box)
                if (d < best) {
                    offset = j
                    best = d
                    if (d == 0.0) break
                }
            }
            if (offset < 0 || (exact && best > 4.0)) return null
            if (offset > 0 && line.text[offset].isLowSurrogate() && line.text[offset - 1].isHighSurrogate()) offset--
            return Position(i, offset)
        }
    }
}
