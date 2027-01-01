package io.github.ziracode.pdflib.internal

import io.github.ziracode.pdflib.ByteArraySource
import io.github.ziracode.pdflib.PdfException
import io.github.ziracode.pdflib.PdfLimits

/**
 * A character map read from a CMap stream: codespace ranges, code to Unicode
 * (`bfchar`/`bfrange`, as in `/ToUnicode`) and code to CID (`cidchar`/`cidrange`).
 * Sizes are capped so hostile maps stay small.
 */
internal class CMap {
    class Codespace(val length: Int, val lo: Long, val hi: Long)

    private class Range(val key: Long, val hi: Long, val length: Int, val base: String?, val cid: Int)

    val codespaces = ArrayList<Codespace>()
    private val bfSingles = HashMap<Long, String>()
    private val cidSingles = HashMap<Long, Int>()
    private val bfRanges = ArrayList<Range>()
    private val cidRanges = ArrayList<Range>()
    private var sorted = false
    private var entries = 0

    val hasUnicode: Boolean get() = bfSingles.isNotEmpty() || bfRanges.isNotEmpty()
    val hasCids: Boolean get() = cidSingles.isNotEmpty() || cidRanges.isNotEmpty()

    private fun key(length: Int, code: Long): Long = (length.toLong() shl 40) or code

    fun unicode(code: Long, length: Int): String? {
        val k = key(length, code)
        bfSingles[k]?.let { return it }
        val r = find(bfRanges, k) ?: return null
        val base = r.base ?: return null
        if (base.isEmpty()) return null
        val off = (k - r.key).toInt()
        if (off == 0) return base
        val last = base[base.length - 1].code + off
        return base.substring(0, base.length - 1) + last.toChar()
    }

    fun cid(code: Long, length: Int): Int? {
        val k = key(length, code)
        cidSingles[k]?.let { return it }
        val r = find(cidRanges, k) ?: return null
        return r.cid + (k - r.key).toInt()
    }

    private fun find(list: List<Range>, k: Long): Range? {
        if (list.isEmpty()) return null
        if (!sorted) {
            bfRanges.sortBy { it.key }
            cidRanges.sortBy { it.key }
            sorted = true
        }
        var lo = 0
        var hi = list.size - 1
        var best = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (list[mid].key <= k) {
                best = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        // overlapping ranges are rare; look back a little for one that still covers k
        var i = best
        var tries = 0
        while (i >= 0 && tries < 4) {
            val r = list[i]
            if (k <= r.key + r.hi) return r
            i--
            tries++
        }
        return null
    }

    // ------------------------------------------------------------- parsing

    companion object {
        private const val MAX_ENTRIES = 200_000
        private const val MAX_RANGE = 65_536

        fun parse(data: ByteArray, limits: PdfLimits): CMap {
            val map = CMap()
            val lx = Lexer(ByteArraySource(data), limits)
            val block = ArrayList<PdfObject>()
            var mode: String? = null
            var tokens = 0
            while (tokens++ < 2_000_000) {
                val before = lx.pos
                val o = try {
                    lx.readObject(false)
                } catch (e: PdfException) {
                    if (lx.pos <= before) lx.pos = before + 1
                    continue
                }
                if (o is PdfEof) break
                if (o is PdfKeyword) {
                    val t = o.text
                    when {
                        t.startsWith("begin") -> {
                            mode = t.substring(5)
                            block.clear()
                        }
                        t.startsWith("end") -> {
                            if (mode != null) map.apply(mode, block)
                            mode = null
                            block.clear()
                        }
                    }
                } else if (mode != null) {
                    if (block.size < 3_000_000) block.add(o)
                }
            }
            return map
        }

        private fun codeOf(s: PdfString): Long {
            var v = 0L
            for (b in s.bytes) v = (v shl 8) or (b.toLong() and 0xFF)
            return v
        }

        private fun lenOf(s: PdfString): Int = s.bytes.size.coerceIn(1, 4)

        private fun textOf(o: PdfObject): String? = when (o) {
            is PdfString -> when {
                o.bytes.isEmpty() -> null
                o.bytes.size % 2 == 0 -> String(o.bytes, Charsets.UTF_16BE)
                else -> String(o.bytes, Charsets.ISO_8859_1)
            }
            is PdfName -> GlyphNames.toUnicode(o.name)
            else -> null
        }
    }

    private fun apply(mode: String, t: List<PdfObject>) {
        when (mode) {
            "codespacerange" -> {
                var i = 0
                while (i + 1 < t.size) {
                    val a = t[i] as? PdfString
                    val b = t[i + 1] as? PdfString
                    if (a != null && b != null && codespaces.size < 64) {
                        codespaces.add(Codespace(lenOf(a), codeOf(a), codeOf(b)))
                    }
                    i += 2
                }
            }
            "bfchar" -> {
                var i = 0
                while (i + 1 < t.size) {
                    val src = t[i] as? PdfString
                    val dst = textOf(t[i + 1])
                    if (src != null && dst != null && entries++ < MAX_ENTRIES) {
                        bfSingles[key(lenOf(src), codeOf(src))] = dst
                    }
                    i += 2
                }
            }
            "bfrange" -> {
                var i = 0
                while (i + 2 < t.size) {
                    val lo = t[i] as? PdfString
                    val hi = t[i + 1] as? PdfString
                    val dst = t[i + 2]
                    i += 3
                    if (lo == null || hi == null || entries >= MAX_ENTRIES) continue
                    val l = codeOf(lo)
                    val h = minOf(codeOf(hi), l + MAX_RANGE - 1)
                    if (h < l) continue
                    val len = lenOf(lo)
                    if (dst is PdfArray) {
                        for ((n, item) in dst.items.withIndex()) {
                            if (l + n > h || entries++ >= MAX_ENTRIES) break
                            textOf(item)?.let { bfSingles[key(len, l + n)] = it }
                        }
                    } else {
                        val base = textOf(dst) ?: continue
                        entries++
                        bfRanges.add(Range(key(len, l), h - l, len, base, 0))
                    }
                }
            }
            "cidchar" -> {
                var i = 0
                while (i + 1 < t.size) {
                    val src = t[i] as? PdfString
                    val cid = (t[i + 1] as? PdfNumber)?.int
                    if (src != null && cid != null && entries++ < MAX_ENTRIES) {
                        cidSingles[key(lenOf(src), codeOf(src))] = cid
                    }
                    i += 2
                }
            }
            "cidrange" -> {
                var i = 0
                while (i + 2 < t.size) {
                    val lo = t[i] as? PdfString
                    val hi = t[i + 1] as? PdfString
                    val cid = (t[i + 2] as? PdfNumber)?.int
                    i += 3
                    if (lo == null || hi == null || cid == null || entries++ >= MAX_ENTRIES) continue
                    val l = codeOf(lo)
                    val h = codeOf(hi)
                    if (h < l) continue
                    cidRanges.add(Range(key(lenOf(lo), l), h - l, lenOf(lo), null, cid))
                }
            }
        }
    }
}
