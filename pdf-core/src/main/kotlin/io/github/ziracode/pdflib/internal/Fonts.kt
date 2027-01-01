package io.github.ziracode.pdflib.internal

import io.github.ziracode.pdflib.PdfException

/** Receives the glyphs of one shown string: Unicode text, advance in 1/1000 em, and whether word spacing applies. */
internal fun interface GlyphSink {
    fun glyph(text: String, width: Double, isSpace: Boolean)
}

/** What the text extractor needs from a font: character codes to Unicode and advances. */
internal abstract class PdfFont {
    /** Ascent and descent in em (descent is negative). */
    var ascent: Double = 0.8
    var descent: Double = -0.2

    abstract fun decode(bytes: ByteArray, sink: GlyphSink)
}

/** One-byte-code fonts: Type1, TrueType, MMType1 and Type3. */
internal class SimpleFont(
    private val unicode: Array<String?>,
    private val widths: DoubleArray,
) : PdfFont() {
    override fun decode(bytes: ByteArray, sink: GlyphSink) {
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            sink.glyph(unicode[c] ?: "", widths[c], c == 32)
        }
    }
}

/** Composite (Type0) fonts with 1 to 4 byte codes. */
internal class Type0Font(
    private val codespaces: List<CMap.Codespace>,
    private val encoding: CMap?,
    private val toUnicode: CMap?,
    private val codesAreUnicode: Boolean,
    private val defaultWidth: Double,
    private val singles: Map<Int, Double>,
    private val ranges: List<DoubleArray>,
) : PdfFont() {
    private val minLength = codespaces.minOfOrNull { it.length } ?: 2

    override fun decode(bytes: ByteArray, sink: GlyphSink) {
        var i = 0
        while (i < bytes.size) {
            var len = codeLength(bytes, i)
            if (i + len > bytes.size) len = bytes.size - i
            var code = 0L
            for (k in 0 until len) code = (code shl 8) or (bytes[i + k].toLong() and 0xFF)
            i += len
            val cid = encoding?.cid(code, len) ?: code.toInt()
            val text = toUnicode?.unicode(code, len)
                ?: if (codesAreUnicode && code in 1..0xFFFF) code.toInt().toChar().toString() else "�"
            sink.glyph(text, widthOf(cid), len == 1 && code == 32L)
        }
    }

    private fun codeLength(b: ByteArray, at: Int): Int {
        if (codespaces.isEmpty()) return 2
        for (len in 1..4) {
            if (at + len > b.size) break
            var code = 0L
            for (k in 0 until len) code = (code shl 8) or (b[at + k].toLong() and 0xFF)
            for (cs in codespaces) {
                if (cs.length == len && inRange(b, at, len, cs)) return len
            }
        }
        return minLength
    }

    private fun inRange(b: ByteArray, at: Int, len: Int, cs: CMap.Codespace): Boolean {
        for (k in 0 until len) {
            val shift = 8 * (len - 1 - k)
            val lo = (cs.lo shr shift) and 0xFF
            val hi = (cs.hi shr shift) and 0xFF
            val v = b[at + k].toLong() and 0xFF
            if (v < lo || v > hi) return false
        }
        return true
    }

    private fun widthOf(cid: Int): Double {
        singles[cid]?.let { return it }
        for (r in ranges) if (cid >= r[0] && cid <= r[1]) return r[2]
        return defaultWidth
    }
}

internal class FontLoader(private val file: PdfFile) {

    fun fallback(): PdfFont {
        val table = GlyphNames.baseEncoding("WinAnsiEncoding")
        val w = DoubleArray(256)
        fillStandardWidths(w, table, Family.SANS)
        return SimpleFont(table, w)
    }

    fun load(obj: PdfObject?): PdfFont {
        val d = file.dictOf(obj) ?: return fallback()
        return try {
            val font = if (file.getName(d, "Subtype") == "Type0") type0(d) else simple(d)
            applyMetrics(font, if (file.getName(d, "Subtype") == "Type0") descendant(d) ?: d else d)
            font
        } catch (e: PdfException) {
            if (e.code == PdfException.Code.IO_ERROR) throw e
            fallback()
        }
    }

    private fun applyMetrics(font: PdfFont, d: PdfDict) {
        val fd = file.dictOf(d.map["FontDescriptor"]) ?: return
        val asc = (file.get(fd, "Ascent") as? PdfNumber)?.value?.div(1000.0)
        val desc = (file.get(fd, "Descent") as? PdfNumber)?.value?.div(1000.0)
        if (asc != null && asc.isFinite() && asc > 0.3) font.ascent = minOf(asc, 0.95)
        if (desc != null && desc.isFinite() && desc < 0) font.descent = maxOf(desc, -0.3)
    }

    private fun toUnicodeMap(d: PdfDict): CMap? {
        val s = file.resolve(d.map["ToUnicode"]) as? PdfStream ?: return null
        return try {
            CMap.parse(file.decodeStream(s), file.limits).takeIf { it.hasUnicode }
        } catch (e: PdfException) {
            if (e.code == PdfException.Code.IO_ERROR) throw e
            null
        }
    }

    // ------------------------------------------------------------- simple fonts

    private enum class Family { SANS, SERIF, MONO }

    private fun simple(d: PdfDict): PdfFont {
        val subtype = file.getName(d, "Subtype")
        var baseName: String? = null
        var diffs: PdfArray? = null
        when (val enc = file.resolve(d.map["Encoding"])) {
            is PdfName -> baseName = enc.name
            is PdfDict -> {
                baseName = file.getName(enc, "BaseEncoding")
                diffs = file.get(enc, "Differences") as? PdfArray
            }
            else -> {}
        }
        val table = GlyphNames.baseEncoding(baseName ?: if (subtype == "TrueType") "WinAnsiEncoding" else null)
        if (diffs != null) {
            var code = 0
            for (item in diffs.items) {
                when (val r = file.resolve(item)) {
                    is PdfNumber -> code = r.int
                    is PdfName -> {
                        if (code in 0..255) table[code] = GlyphNames.toUnicode(r.name) ?: "�"
                        code++
                    }
                    else -> {}
                }
            }
        }
        toUnicodeMap(d)?.let { cm ->
            for (c in 0..255) {
                (cm.unicode(c.toLong(), 1) ?: cm.unicode(c.toLong(), 2))?.let { table[c] = it }
            }
        }

        val w = DoubleArray(256)
        val widthsArr = file.get(d, "Widths") as? PdfArray
        val fd = file.dictOf(d.map["FontDescriptor"])
        val missing = fd?.let { (file.get(it, "MissingWidth") as? PdfNumber)?.value } ?: 0.0
        if (widthsArr != null) {
            var scale = 1.0
            if (subtype == "Type3") {
                val fm = file.get(d, "FontMatrix") as? PdfArray
                val a = (file.resolve(fm?.items?.firstOrNull()) as? PdfNumber)?.value
                if (a != null && a.isFinite() && a != 0.0) scale = a * 1000.0
            }
            val first = file.getInt(d, "FirstChar") ?: 0
            for (c in 0..255) w[c] = missing
            for ((i, item) in widthsArr.items.withIndex()) {
                val c = first + i
                if (c !in 0..255) continue
                val v = (file.resolve(item) as? PdfNumber)?.value ?: continue
                if (v.isFinite()) w[c] = v * scale
            }
        } else {
            val name = file.getName(d, "BaseFont") ?: ""
            fillStandardWidths(w, table, familyOf(name))
        }
        return SimpleFont(table, w)
    }

    private fun familyOf(baseFont: String): Family {
        val n = baseFont.substringAfter('+').lowercase()
        return when {
            "courier" in n || "mono" in n || "consolas" in n -> Family.MONO
            "sans" in n || "helvetica" in n || "arial" in n -> Family.SANS
            "times" in n || "serif" in n || "georgia" in n || "garamond" in n || "palatino" in n || "book" in n -> Family.SERIF
            else -> Family.SANS
        }
    }

    private fun fillStandardWidths(w: DoubleArray, table: Array<String?>, family: Family) {
        for (c in 0..255) {
            val ch = table[c]?.singleOrNull()
            w[c] = when {
                family == Family.MONO -> 600.0
                ch != null && ch.code in 32..126 -> (if (family == Family.SERIF) TIMES else HELVETICA)[ch.code - 32].toDouble()
                family == Family.SERIF -> 500.0
                else -> 556.0
            }
        }
    }

    // ------------------------------------------------------------- Type0 fonts

    private fun descendant(d: PdfDict): PdfDict? =
        (file.get(d, "DescendantFonts") as? PdfArray)?.items?.firstOrNull()?.let { file.dictOf(it) }

    private fun type0(d: PdfDict): PdfFont {
        val desc = descendant(d)
        var encoding: CMap? = null
        var unicodeCodes = false
        when (val e = file.resolve(d.map["Encoding"])) {
            is PdfName -> unicodeCodes = "UCS2" in e.name || "UTF16" in e.name
            is PdfStream -> encoding = try {
                CMap.parse(file.decodeStream(e), file.limits)
            } catch (ex: PdfException) {
                if (ex.code == PdfException.Code.IO_ERROR) throw ex
                null
            }
            else -> {}
        }
        val singles = HashMap<Int, Double>()
        val ranges = ArrayList<DoubleArray>()
        var dw = 1000.0
        if (desc != null) {
            (file.get(desc, "DW") as? PdfNumber)?.value?.takeIf { it.isFinite() }?.let { dw = it }
            val wArr = file.get(desc, "W") as? PdfArray
            if (wArr != null) parseWidths(wArr, singles, ranges)
        }
        return Type0Font(
            encoding?.codespaces?.toList().orEmpty(),
            encoding?.takeIf { it.hasCids },
            toUnicodeMap(d),
            unicodeCodes,
            dw,
            singles,
            ranges,
        )
    }

    private fun parseWidths(w: PdfArray, singles: MutableMap<Int, Double>, ranges: MutableList<DoubleArray>) {
        val items = w.items
        var i = 0
        while (i + 1 < items.size) {
            val c = (file.resolve(items[i]) as? PdfNumber)?.int ?: return
            when (val next = file.resolve(items[i + 1])) {
                is PdfArray -> {
                    for ((k, x) in next.items.withIndex()) {
                        val v = (file.resolve(x) as? PdfNumber)?.value ?: continue
                        if (singles.size < MAX_WIDTHS) singles[c + k] = v
                    }
                    i += 2
                }
                is PdfNumber -> {
                    if (i + 2 >= items.size) return
                    val v = (file.resolve(items[i + 2]) as? PdfNumber)?.value ?: return
                    if (ranges.size < MAX_WIDTHS / 10) ranges.add(doubleArrayOf(c.toDouble(), next.value, v))
                    i += 3
                }
                else -> return
            }
        }
    }

    private companion object {
        const val MAX_WIDTHS = 100_000

        // Widths of ASCII 32..126 for Helvetica and Times-Roman (Adobe core 14 metrics).
        val HELVETICA = intArrayOf(
            278, 278, 355, 556, 556, 889, 667, 191, 333, 333, 389, 584, 278, 333, 278, 278,
            556, 556, 556, 556, 556, 556, 556, 556, 556, 556, 278, 278, 584, 584, 584, 556,
            1015, 667, 667, 722, 722, 667, 611, 778, 722, 278, 500, 667, 556, 833, 722, 778,
            667, 778, 722, 667, 611, 722, 667, 944, 667, 667, 611, 278, 278, 278, 469, 556,
            333, 556, 556, 500, 556, 556, 278, 556, 556, 222, 222, 500, 222, 833, 556, 556,
            556, 556, 333, 500, 278, 556, 500, 722, 500, 500, 500, 334, 260, 334, 584,
        )
        val TIMES = intArrayOf(
            250, 333, 408, 500, 500, 833, 778, 180, 333, 333, 500, 564, 250, 333, 250, 278,
            500, 500, 500, 500, 500, 500, 500, 500, 500, 500, 278, 278, 564, 564, 564, 444,
            921, 722, 667, 667, 722, 611, 556, 722, 722, 333, 389, 722, 611, 889, 722, 722,
            556, 722, 667, 556, 611, 722, 722, 944, 722, 722, 611, 333, 278, 333, 469, 500,
            333, 444, 500, 444, 500, 444, 333, 500, 500, 278, 278, 500, 278, 778, 500, 500,
            500, 500, 333, 389, 278, 500, 500, 722, 500, 500, 444, 480, 200, 480, 541,
        )
    }
}
