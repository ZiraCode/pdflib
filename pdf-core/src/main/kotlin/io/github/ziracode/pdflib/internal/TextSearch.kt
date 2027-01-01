package io.github.ziracode.pdflib.internal

import io.github.ziracode.pdflib.PdfPageText
import io.github.ziracode.pdflib.PdfRect
import io.github.ziracode.pdflib.PdfSearchHit
import java.text.Normalizer

/** A hit: the [item] (block, row...) that holds it and the [start, end) range inside that item's text. */
internal data class SearchMatch(val item: Int, val start: Int, val end: Int)

/**
 * Search that ignores case and accents ("cafe" finds "Café", "ñ" matches "n")
 * and treats every kind of space (including the non-breaking space of "1 234")
 * as a plain space. Same logic as the search of Lector de Documentos.
 *
 * The texts are normalised once into an [Index]; each search is then a plain
 * substring scan. Matches are reported in the coordinates of the ORIGINAL text.
 */
internal object TextSearch {

    const val MAX_MATCHES = 5000

    class Index(private val originals: List<String>) {
        private val normalized: Array<String>
        private val maps: Array<IntArray?>

        init {
            val norm = arrayOfNulls<String>(originals.size)
            val map = arrayOfNulls<IntArray>(originals.size)
            var scratch = IntArray(256)
            for ((i, text) in originals.withIndex()) {
                val sb = StringBuilder(text.length)
                if (scratch.size < text.length * 2) scratch = IntArray(text.length * 2 + 16)
                var deviated = false
                for (c in text.indices) {
                    val before = sb.length
                    appendNormalized(text[c], sb)
                    val produced = sb.length - before
                    if (produced != 1) deviated = true
                    for (k in before until sb.length) {
                        if (k >= scratch.size) scratch = scratch.copyOf(scratch.size * 2)
                        scratch[k] = c
                    }
                }
                norm[i] = sb.toString()
                map[i] = if (deviated) scratch.copyOf(sb.length) else null
            }
            @Suppress("UNCHECKED_CAST")
            normalized = norm as Array<String>
            maps = map
        }

        fun search(query: String, maxMatches: Int = MAX_MATCHES): List<SearchMatch> {
            val q = normalize(query).trim()
            if (q.isEmpty()) return emptyList()
            val result = ArrayList<SearchMatch>()
            for (item in normalized.indices) {
                val text = normalized[item]
                var from = 0
                while (true) {
                    val at = text.indexOf(q, from)
                    if (at < 0) break
                    val map = maps[item]
                    val original = originals[item]
                    val start = map?.get(at) ?: at
                    var end = (map?.get(at + q.length - 1) ?: (at + q.length - 1)) + 1
                    // A combining mark right after the last letter belongs to it.
                    while (end < original.length && isMark(original[end])) end++
                    result.add(SearchMatch(item, start, end))
                    if (result.size >= maxMatches) return result
                    from = at + q.length
                }
            }
            return result
        }
    }

    /** Lowercase, accent-free form used to compare texts. */
    fun normalize(text: String): String {
        val sb = StringBuilder(text.length)
        for (c in text) appendNormalized(c, sb)
        return sb.toString()
    }

    private fun appendNormalized(c: Char, sb: StringBuilder) {
        if (c.code < 0x80) {
            sb.append(if (c in 'A'..'Z') c + 32 else if (c == '\t' || c == '\r' || c == '\n') ' ' else c)
            return
        }
        if (Character.isSpaceChar(c)) {
            sb.append(' ')
            return
        }
        if (isMark(c)) return
        val decomposed = Normalizer.normalize(c.toString(), Normalizer.Form.NFD)
        for (d in decomposed) {
            if (!isMark(d)) sb.append(Character.toLowerCase(d))
        }
    }

    private fun isMark(c: Char): Boolean {
        val type = Character.getType(c)
        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()
    }

    /**
     * Searches one page. The lines are joined with a space, so a phrase that
     * wraps over two lines is still found; every hit gets one box per line.
     */
    fun searchPage(page: PdfPageText, query: String, maxMatches: Int): List<PdfSearchHit> {
        if (page.lines.isEmpty() || maxMatches <= 0) return emptyList()
        val joined = page.lines.joinToString(" ") { it.text }
        val starts = IntArray(page.lines.size)
        var offset = 0
        for ((i, line) in page.lines.withIndex()) {
            starts[i] = offset
            offset += line.text.length + 1
        }
        val out = ArrayList<PdfSearchHit>()
        for (m in Index(listOf(joined)).search(query, maxMatches)) {
            val rects = ArrayList<PdfRect>()
            for ((i, line) in page.lines.withIndex()) {
                val s = maxOf(m.start, starts[i]) - starts[i]
                val e = minOf(m.end, starts[i] + line.text.length) - starts[i]
                if (s < e) line.rect(s, e)?.let { rects.add(it) }
            }
            if (rects.isEmpty()) continue
            val from = maxOf(0, m.start - 30)
            val to = minOf(joined.length, m.end + 30)
            out.add(PdfSearchHit(page.pageIndex, rects, joined.substring(from, to)))
        }
        return out
    }
}
