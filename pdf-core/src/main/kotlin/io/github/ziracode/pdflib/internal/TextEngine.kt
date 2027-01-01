package io.github.ziracode.pdflib.internal

import io.github.ziracode.pdflib.PdfException
import io.github.ziracode.pdflib.PdfPage
import io.github.ziracode.pdflib.PdfPageText
import io.github.ziracode.pdflib.PdfRect
import io.github.ziracode.pdflib.PdfTextLine
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/** One shown glyph in PDF user space: baseline start/end, unit direction, ascent and descent vectors. */
internal class RawGlyph(
    val text: String,
    val x0: Double, val y0: Double,
    val x1: Double, val y1: Double,
    val ux: Double, val uy: Double,
    val upX: Double, val upY: Double,
    val dnX: Double, val dnY: Double,
    val size: Double,
)

/** A laid-out line: [boxes] holds minX, minY, maxX, maxY (PDF user space) for each char of [text]. */
internal class LayoutLine(val text: String, val boxes: DoubleArray)

/** Extracts and caches the text of pages. */
internal class TextEngine(private val file: PdfFile) {
    private val loader = FontLoader(file)
    private val fontCache = object : LinkedHashMap<Int, PdfFont>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, PdfFont>?) = size > 48
    }
    private val pageCache = object : LinkedHashMap<Int, PdfPageText>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, PdfPageText>?) = size > 6
    }
    private val defaultFont by lazy { loader.fallback() }

    fun pageText(page: PdfPage, node: PageNode): PdfPageText {
        pageCache[page.index]?.let { return it }
        val glyphs = Extractor().run(node)
        val lines = TextLayout.build(glyphs).map { toPublic(it, page) }
        val result = PdfPageText(page.index, lines)
        pageCache[page.index] = result
        return result
    }

    private fun toPublic(l: LayoutLine, page: PdfPage): PdfTextLine {
        val n = l.text.length
        val out = FloatArray(n * 4)
        var bl = Double.MAX_VALUE
        var bt = Double.MAX_VALUE
        var br = -Double.MAX_VALUE
        var bb = -Double.MAX_VALUE
        for (i in 0 until n) {
            val o = i * 4
            val r = page.displayRect(
                io.github.ziracode.pdflib.PdfBox(l.boxes[o], l.boxes[o + 1], l.boxes[o + 2], l.boxes[o + 3]),
            )
            out[o] = r.left.toFloat()
            out[o + 1] = r.top.toFloat()
            out[o + 2] = r.right.toFloat()
            out[o + 3] = r.bottom.toFloat()
            if (r.left < bl) bl = r.left
            if (r.top < bt) bt = r.top
            if (r.right > br) br = r.right
            if (r.bottom > bb) bb = r.bottom
        }
        return PdfTextLine(l.text, PdfRect(bl, bt, br, bb), out)
    }

    // ------------------------------------------------------------- interpreter

    private class GState(
        var ctm: DoubleArray,
        var font: PdfFont? = null,
        var size: Double = 0.0,
        var tc: Double = 0.0,
        var tw: Double = 0.0,
        var th: Double = 1.0,
        var tl: Double = 0.0,
        var rise: Double = 0.0,
    ) {
        fun copy() = GState(ctm.copyOf(), font, size, tc, tw, th, tl, rise)
    }

    private inner class Extractor {
        val glyphs = ArrayList<RawGlyph>()
        val budget = intArrayOf(file.limits.maxOperatorsPerContentStream)
        val formData = HashMap<Int, ByteArray>()
        val activeForms = HashSet<Int>()
        val localFonts = IdentityHashMap<PdfObject, PdfFont>()

        fun run(node: PageNode): List<RawGlyph> {
            val resources = file.dictOf(node.inherited.resources)
            for (data in pageStreams(node.dict)) {
                if (glyphs.size >= file.limits.maxGlyphsPerPage || budget[0] <= 0) break
                runStream(data, resources, GState(doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)), 0)
            }
            return glyphs
        }

        private fun pageStreams(page: PdfDict): List<ByteArray> {
            val out = ArrayList<ByteArray>()
            val streams = ArrayList<PdfStream>()
            when (val c = file.get(page, "Contents")) {
                is PdfStream -> streams.add(c)
                is PdfArray -> for (item in c.items) (file.resolve(item) as? PdfStream)?.let { streams.add(it) }
                else -> {}
            }
            // Operators may be split across streams only at token boundaries, so decode each one apart.
            for (s in streams) decode(s)?.let { out.add(it) }
            return out
        }

        private fun decode(s: PdfStream): ByteArray? = try {
            file.decodeStream(s)
        } catch (e: PdfException) {
            if (e.code == PdfException.Code.IO_ERROR) throw e
            null
        }

        private fun num(a: List<PdfObject>, i: Int): Double {
            val n = a.getOrNull(i) as? PdfNumber ?: return 0.0
            return if (n.value.isFinite()) n.value else 0.0
        }

        fun runStream(data: ByteArray, resources: PdfDict?, start: GState, depth: Int) {
            val stack = ArrayList<GState>()
            var gs = start
            var tm = doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
            var tlm = tm.copyOf()

            fun moveLine(tx: Double, ty: Double) {
                tlm[4] += tx * tlm[0] + ty * tlm[2]
                tlm[5] += tx * tlm[1] + ty * tlm[3]
                tm = tlm.copyOf()
            }

            fun show(bytes: ByteArray) {
                val f = gs.font ?: defaultFont
                val g = gs
                f.decode(bytes) { text, w, isSpace ->
                    val fs = g.size
                    val t = mul(doubleArrayOf(fs * g.th, 0.0, 0.0, fs, 0.0, g.rise), tm)
                    val trm = mul(t, g.ctm)
                    val w0 = w / 1000.0
                    if (text.isNotEmpty() && glyphs.size < file.limits.maxGlyphsPerPage && trm.all { it.isFinite() }) {
                        val len = hypot(trm[0], trm[1])
                        glyphs.add(
                            RawGlyph(
                                text,
                                trm[4], trm[5],
                                trm[0] * w0 + trm[4], trm[1] * w0 + trm[5],
                                if (len > 0) trm[0] / len else 1.0, if (len > 0) trm[1] / len else 0.0,
                                trm[2] * f.ascent, trm[3] * f.ascent,
                                trm[2] * f.descent, trm[3] * f.descent,
                                hypot(trm[2], trm[3]),
                            ),
                        )
                    }
                    val tx = (w0 * fs + g.tc + (if (isSpace) g.tw else 0.0)) * g.th
                    tm[4] += tx * tm[0]
                    tm[5] += tx * tm[1]
                }
            }

            ContentStream.run(data, file.limits, budget) { op, a ->
                when (op) {
                    "q" -> if (stack.size < 256) {
                        stack.add(gs)
                        gs = gs.copy()
                    }
                    "Q" -> if (stack.isNotEmpty()) gs = stack.removeAt(stack.size - 1)
                    "cm" -> if (a.size >= 6) {
                        gs.ctm = mul(doubleArrayOf(num(a, 0), num(a, 1), num(a, 2), num(a, 3), num(a, 4), num(a, 5)), gs.ctm)
                    }
                    "BT" -> {
                        tm = doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
                        tlm = tm.copyOf()
                    }
                    "Tf" -> if (a.size >= 2) {
                        gs.font = fontFor(resources, (a[0] as? PdfName)?.name)
                        gs.size = num(a, 1)
                    }
                    "Tc" -> gs.tc = num(a, 0)
                    "Tw" -> gs.tw = num(a, 0)
                    "Tz" -> gs.th = num(a, 0) / 100.0
                    "TL" -> gs.tl = num(a, 0)
                    "Ts" -> gs.rise = num(a, 0)
                    "Td" -> moveLine(num(a, 0), num(a, 1))
                    "TD" -> {
                        gs.tl = -num(a, 1)
                        moveLine(num(a, 0), num(a, 1))
                    }
                    "Tm" -> if (a.size >= 6) {
                        tlm = doubleArrayOf(num(a, 0), num(a, 1), num(a, 2), num(a, 3), num(a, 4), num(a, 5))
                        tm = tlm.copyOf()
                    }
                    "T*" -> moveLine(0.0, -gs.tl)
                    "Tj" -> (a.lastOrNull() as? PdfString)?.let { show(it.bytes) }
                    "'" -> {
                        moveLine(0.0, -gs.tl)
                        (a.lastOrNull() as? PdfString)?.let { show(it.bytes) }
                    }
                    "\"" -> {
                        gs.tw = num(a, 0)
                        gs.tc = num(a, 1)
                        moveLine(0.0, -gs.tl)
                        (a.lastOrNull() as? PdfString)?.let { show(it.bytes) }
                    }
                    "TJ" -> (a.firstOrNull() as? PdfArray)?.let { arr ->
                        for (item in arr.items) {
                            when (item) {
                                is PdfString -> show(item.bytes)
                                is PdfNumber -> if (item.value.isFinite()) {
                                    val tx = -item.value / 1000.0 * gs.size * gs.th
                                    tm[4] += tx * tm[0]
                                    tm[5] += tx * tm[1]
                                }
                                else -> {}
                            }
                        }
                    }
                    "Do" -> (a.firstOrNull() as? PdfName)?.let { doForm(it.name, resources, gs, depth) }
                    else -> {}
                }
            }
        }

        private fun fontFor(resources: PdfDict?, name: String?): PdfFont {
            if (name == null || resources == null) return defaultFont
            val fonts = file.dictOf(resources.map["Font"]) ?: return defaultFont
            val raw = fonts.map[name] ?: return defaultFont
            if (raw is PdfRef) {
                fontCache[raw.num]?.let { return it }
                val f = loader.load(raw)
                fontCache[raw.num] = f
                return f
            }
            return localFonts.getOrPut(raw) { loader.load(raw) }
        }

        private fun doForm(name: String, resources: PdfDict?, gs: GState, depth: Int) {
            if (depth >= file.limits.maxFormDepth) return
            val xobjects = file.dictOf(resources?.map?.get("XObject")) ?: return
            val raw = xobjects.map[name] ?: return
            val s = file.resolve(raw) as? PdfStream ?: return
            if (file.getName(s.dict, "Subtype") != "Form") return
            val num = (raw as? PdfRef)?.num ?: -1
            if (num >= 0 && !activeForms.add(num)) return
            try {
                val data = if (num >= 0) formData[num] ?: decode(s)?.also { formData[num] = it } else decode(s)
                if (data != null) {
                    val m = matrixOf(file.get(s.dict, "Matrix"))
                    val inner = gs.copy()
                    if (m != null) inner.ctm = mul(m, gs.ctm)
                    runStream(data, file.dictOf(s.dict.map["Resources"]) ?: resources, inner, depth + 1)
                }
            } finally {
                if (num >= 0) activeForms.remove(num)
            }
        }

        private fun matrixOf(o: PdfObject): DoubleArray? {
            val arr = o as? PdfArray ?: return null
            if (arr.items.size < 6) return null
            val m = DoubleArray(6)
            for (i in 0 until 6) {
                val v = (file.resolve(arr.items[i]) as? PdfNumber)?.value ?: return null
                if (!v.isFinite()) return null
                m[i] = v
            }
            return m
        }
    }

    private companion object {
        /** `a x b` for PDF row-vector matrices `[a b c d e f]`. */
        fun mul(p: DoubleArray, q: DoubleArray): DoubleArray = doubleArrayOf(
            p[0] * q[0] + p[1] * q[2],
            p[0] * q[1] + p[1] * q[3],
            p[2] * q[0] + p[3] * q[2],
            p[2] * q[1] + p[3] * q[3],
            p[4] * q[0] + p[5] * q[2] + q[4],
            p[4] * q[1] + p[5] * q[3] + q[5],
        )
    }
}

/** Turns glyphs (in content order) into lines and inserts spaces where text is visibly separated. */
internal object TextLayout {
    private const val SPACE_GAP = 0.18      // em; wider gaps get a synthetic space
    private const val NEW_LINE_GAP = 2.5    // em; farther apart on the same baseline starts a new line

    private class Builder {
        val sb = StringBuilder()
        var boxes = DoubleArray(256)
        var endX = 0.0
        var endY = 0.0
        var ux = 1.0
        var uy = 0.0
        var size = 1.0

        fun add(ch: Char, minX: Double, minY: Double, maxX: Double, maxY: Double) {
            val i = sb.length * 4
            if (i + 4 > boxes.size) boxes = boxes.copyOf(boxes.size * 2)
            boxes[i] = minX
            boxes[i + 1] = minY
            boxes[i + 2] = maxX
            boxes[i + 3] = maxY
            sb.append(ch)
        }
    }

    fun build(glyphs: List<RawGlyph>): List<LayoutLine> {
        val out = ArrayList<LayoutLine>()
        var cur: Builder? = null
        var lastText = ""
        var lastX = Double.NaN
        var lastY = Double.NaN

        fun flush() {
            val b = cur ?: return
            var n = b.sb.length
            while (n > 0 && b.sb[n - 1] == ' ') n--
            if (n > 0) out.add(LayoutLine(b.sb.substring(0, n), b.boxes.copyOf(n * 4)))
            cur = null
        }

        for (g in glyphs) {
            val text = clean(g.text)
            if (text.isEmpty()) continue
            val size = maxOf(g.size, 0.1)
            // fake bold / shadow: the same glyph drawn again on top of itself
            if (text == lastText && abs(g.x0 - lastX) < 0.1 * size && abs(g.y0 - lastY) < 0.1 * size) continue
            lastText = text
            lastX = g.x0
            lastY = g.y0

            var b = cur
            if (b != null) {
                val dx = g.x0 - b.endX
                val dy = g.y0 - b.endY
                val along = dx * b.ux + dy * b.uy
                val across = -dx * b.uy + dy * b.ux
                val minSize = minOf(size, b.size)
                val same = g.ux * b.ux + g.uy * b.uy > 0.9 && abs(across) <= 0.5 * minSize &&
                    along >= -size && along <= NEW_LINE_GAP * size
                if (same) {
                    val last = b.sb.lastOrNull()
                    if (along > SPACE_GAP * size && last != ' ' && text[0] != ' ') {
                        val xs = minOf(b.endX, g.x0)
                        val xe = maxOf(b.endX, g.x0)
                        val ys = minOf(minOf(b.endY, g.y0), minOf(b.endY + g.dnY, g.y0 + g.dnY))
                        val ye = maxOf(maxOf(b.endY, g.y0), maxOf(b.endY + g.upY, g.y0 + g.upY))
                        b.add(' ', xs, ys, xe, ye)
                    }
                } else {
                    flush()
                    b = null
                }
            }
            if (b == null) {
                b = Builder()
                cur = b
            }
            val n = text.length
            for (k in 0 until n) {
                val ch = text[k]
                if (ch == ' ' && b.sb.isEmpty()) continue
                val s0 = k.toDouble() / n
                val s1 = (k + 1).toDouble() / n
                val ax = g.x0 + (g.x1 - g.x0) * s0
                val ay = g.y0 + (g.y1 - g.y0) * s0
                val bx = g.x0 + (g.x1 - g.x0) * s1
                val by = g.y0 + (g.y1 - g.y0) * s1
                val minX = minOf(minOf(ax + g.dnX, ax + g.upX), minOf(bx + g.dnX, bx + g.upX))
                val maxX = maxOf(maxOf(ax + g.dnX, ax + g.upX), maxOf(bx + g.dnX, bx + g.upX))
                val minY = minOf(minOf(ay + g.dnY, ay + g.upY), minOf(by + g.dnY, by + g.upY))
                val maxY = maxOf(maxOf(ay + g.dnY, ay + g.upY), maxOf(by + g.dnY, by + g.upY))
                b.add(ch, minX, minY, maxX, maxY)
            }
            b.endX = g.x1
            b.endY = g.y1
            b.ux = g.ux
            b.uy = g.uy
            b.size = size
        }
        flush()
        return out
    }

    /** Expands ligatures, maps odd spaces and control characters to plain spaces, drops invisible marks. */
    private fun clean(s: String): String {
        var needs = false
        for (c in s) {
            if (c.code < 0x20 || c.code in 0x7F..0xA0 || c.code in 0xFB00..0xFB06 || c == '\u00AD' ||
                c == '\u200B' || c == '\uFEFF' || c == '\u2028' || c == '\u2029'
            ) {
                needs = true
                break
            }
        }
        if (!needs) return s
        val sb = StringBuilder(s.length + 2)
        for (c in s) {
            when {
                c == '\u00AD' || c == '\u200B' || c == '\uFEFF' -> {}
                c.code < 0x20 || c.code in 0x7F..0xA0 || c == '\u2028' || c == '\u2029' -> sb.append(' ')
                c == 'ﬀ' -> sb.append("ff")
                c == 'ﬁ' -> sb.append("fi")
                c == 'ﬂ' -> sb.append("fl")
                c == 'ﬃ' -> sb.append("ffi")
                c == 'ﬄ' -> sb.append("ffl")
                c == 'ﬅ' || c == 'ﬆ' -> sb.append("st")
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }
}
