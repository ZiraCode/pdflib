package io.github.ziracode.pdflib

import java.io.ByteArrayOutputStream
import java.util.zip.Deflater

/** Hand-made PDF generator for tests (classic xref, xref streams, object streams, updates). */
class TestPdf {
    private val objects = LinkedHashMap<Int, ByteArray>()
    private val streamParts = HashMap<Int, Pair<String, ByteArray>>()

    fun obj(num: Int, body: String): TestPdf {
        objects[num] = body.toByteArray(Charsets.ISO_8859_1)
        streamParts.remove(num)
        return this
    }

    /** Adds a stream object; [extraDict] goes inside the dictionary next to /Length. */
    fun stream(num: Int, extraDict: String, data: ByteArray, length: String = data.size.toString()): TestPdf {
        val out = ByteArrayOutputStream()
        out.write("<< $extraDict /Length $length >>\nstream\n".toByteArray(Charsets.ISO_8859_1))
        out.write(data)
        out.write("\nendstream".toByteArray(Charsets.ISO_8859_1))
        objects[num] = out.toByteArray()
        streamParts[num] = Pair(extraDict, data)
        return this
    }

    /** Body of object [n], with its strings and stream data encrypted by [enc] if given. */
    private fun bodyFor(n: Int, enc: TestEncryption?): ByteArray {
        val plain = objects[n]!!
        if (enc == null) return plain
        val parts = streamParts[n]
        if (parts != null) {
            val data = enc.encrypt(n, 0, parts.second)
            val out = ByteArrayOutputStream()
            out.write("<< ${encryptStrings(parts.first, n, enc)} /Length ${data.size} >>\nstream\n".toByteArray(Charsets.ISO_8859_1))
            out.write(data)
            out.write("\nendstream".toByteArray(Charsets.ISO_8859_1))
            return out.toByteArray()
        }
        return encryptStrings(String(plain, Charsets.ISO_8859_1), n, enc).toByteArray(Charsets.ISO_8859_1)
    }

    /** Replaces simple literal strings (no escapes or nesting) and hex strings by encrypted hex strings. */
    private fun encryptStrings(body: String, n: Int, enc: TestEncryption): String =
        STRING.replace(body) { m ->
            val bytes = m.groups[1]?.value?.toByteArray(Charsets.ISO_8859_1)
                ?: m.groups[2]!!.value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            TestEncryption.hex(enc.encrypt(n, 0, bytes))
        }

    /** Standard catalog (1), page tree (2) and pages 3.. with the given page dictionary extras. */
    fun pages(vararg pageExtras: String, treeExtras: String = ""): TestPdf {
        obj(1, "<< /Type /Catalog /Pages 2 0 R >>")
        val kids = pageExtras.indices.joinToString(" ") { "${3 + it} 0 R" }
        obj(2, "<< /Type /Pages /Kids [$kids] /Count ${pageExtras.size} $treeExtras >>")
        pageExtras.forEachIndexed { i, extra -> obj(3 + i, "<< /Type /Page /Parent 2 0 R $extra >>") }
        return this
    }

    /** Classic cross-reference table; with [enc], an encrypted file. */
    fun build(trailerExtra: String = "/Root 1 0 R", enc: TestEncryption? = null): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("%PDF-1.4\n%âãÏÓ\n".toByteArray(Charsets.ISO_8859_1))
        val offsets = HashMap<Int, Int>()
        for (n in objects.keys) {
            offsets[n] = out.size()
            out.write("$n 0 obj\n".toByteArray())
            out.write(bodyFor(n, enc))
            out.write("\nendobj\n".toByteArray())
        }
        val size = (objects.keys.maxOrNull() ?: 0) + 1
        val xrefPos = out.size()
        val sb = StringBuilder("xref\n0 $size\n0000000000 65535 f \n")
        for (n in 1 until size) {
            val o = offsets[n]
            sb.append(if (o == null) "0000000000 00000 f \n" else String.format("%010d 00000 n \n", o))
        }
        val encTrailer = enc?.trailer() ?: ""
        sb.append("trailer\n<< /Size $size $trailerExtra $encTrailer >>\nstartxref\n$xrefPos\n%%EOF\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        return out.toByteArray()
    }

    /**
     * Cross-reference stream (PNG "Up" predictor) and, with [useObjStm], all
     * non-stream objects packed into one Flate-compressed object stream.
     */
    fun buildXrefStream(useObjStm: Boolean, trailerExtra: String = "/Root 1 0 R", enc: TestEncryption? = null): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("%PDF-1.5\n%âãÏÓ\n".toByteArray(Charsets.ISO_8859_1))
        val all = LinkedHashMap(objects)
        // type, field2, field3 per object number
        val entries = HashMap<Int, Triple<Int, Int, Int>>()
        var nextNum = (all.keys.maxOrNull() ?: 0) + 1
        if (useObjStm) {
            val packed = all.filter { !String(it.value, Charsets.ISO_8859_1).contains("stream\n") }.keys.toList()
            val header = StringBuilder()
            val body = StringBuilder()
            for (n in packed) {
                header.append("$n ${body.length} ")
                body.append(String(all[n]!!, Charsets.ISO_8859_1)).append('\n')
            }
            val stmNum = nextNum++
            val content = (header.toString() + body.toString()).toByteArray(Charsets.ISO_8859_1)
            val first = header.length
            packed.forEachIndexed { i, n -> entries[n] = Triple(2, stmNum, i) }
            packed.forEach { all.remove(it) }
            val s = ByteArrayOutputStream()
            s.write("<< /Type /ObjStm /N ${packed.size} /First $first /Filter /FlateDecode /Length ".toByteArray())
            val z = deflate(content).let { if (enc != null) enc.encrypt(stmNum, 0, it) else it }
            s.write("${z.size} >>\nstream\n".toByteArray())
            s.write(z)
            s.write("\nendstream".toByteArray())
            all[stmNum] = s.toByteArray()
        }
        for ((n, body) in all) {
            entries[n] = Triple(1, out.size(), 0)
            out.write("$n 0 obj\n".toByteArray())
            out.write(if (objects.containsKey(n)) bodyFor(n, enc) else body)
            out.write("\nendobj\n".toByteArray())
        }
        val xrefNum = nextNum++
        val size = xrefNum + 1
        entries[xrefNum] = Triple(1, out.size(), 0)
        val rowLen = 1 + 4 + 2
        val raw = ByteArray(size * rowLen)
        for (n in 0 until size) {
            val e = entries[n] ?: Triple(0, 0, if (n == 0) 65535 else 0)
            val o = n * rowLen
            raw[o] = e.first.toByte()
            for (k in 0 until 4) raw[o + 1 + k] = (e.second shr (24 - 8 * k)).toByte()
            raw[o + 5] = (e.third shr 8).toByte()
            raw[o + 6] = e.third.toByte()
        }
        val predicted = pngUp(raw, rowLen)
        val z = deflate(predicted)
        val xrefPos = out.size()
        out.write(
            ("$xrefNum 0 obj\n<< /Type /XRef /Size $size /W [1 4 2] /Filter /FlateDecode " +
                "/DecodeParms << /Predictor 12 /Columns $rowLen >> $trailerExtra ${enc?.trailer() ?: ""} /Length ${z.size} >>\nstream\n")
                .toByteArray(Charsets.ISO_8859_1),
        )
        out.write(z)
        out.write("\nendstream\nendobj\nstartxref\n$xrefPos\n%%EOF\n".toByteArray())
        return out.toByteArray()
    }

    companion object {
        private val STRING = Regex("""\(([^()\\]*)\)|(?<!<)<([0-9A-Fa-f]+)>(?!>)""")

        fun deflate(data: ByteArray): ByteArray {
            val d = Deflater()
            d.setInput(data)
            d.finish()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            while (!d.finished()) out.write(buf, 0, d.deflate(buf))
            d.end()
            return out.toByteArray()
        }

        /** PNG "Up" filter: every row prefixed with 2 and stored as a difference from the row above. */
        fun pngUp(raw: ByteArray, rowLen: Int): ByteArray {
            val rows = raw.size / rowLen
            val out = ByteArray(rows * (rowLen + 1))
            for (r in 0 until rows) {
                out[r * (rowLen + 1)] = 2
                for (i in 0 until rowLen) {
                    val cur = raw[r * rowLen + i].toInt()
                    val up = if (r > 0) raw[(r - 1) * rowLen + i].toInt() else 0
                    out[r * (rowLen + 1) + 1 + i] = (cur - up).toByte()
                }
            }
            return out
        }

        /** [base] plus an incremental update that replaces/adds [updates] (object number to body). */
        fun incrementalUpdate(base: ByteArray, updates: Map<Int, String>, size: Int, trailerExtra: String = "/Root 1 0 R"): ByteArray {
            val prev = String(base, Charsets.ISO_8859_1).substringAfterLast("startxref").trim().lineSequence().first().trim()
            val out = ByteArrayOutputStream()
            out.write(base)
            val offsets = LinkedHashMap<Int, Int>()
            for ((n, body) in updates) {
                offsets[n] = out.size()
                out.write("$n 0 obj\n$body\nendobj\n".toByteArray(Charsets.ISO_8859_1))
            }
            val xrefPos = out.size()
            val sb = StringBuilder("xref\n")
            for ((n, o) in offsets) sb.append("$n 1\n").append(String.format("%010d 00000 n \n", o))
            sb.append("trailer\n<< /Size $size $trailerExtra /Prev $prev >>\nstartxref\n$xrefPos\n%%EOF\n")
            out.write(sb.toString().toByteArray())
            return out.toByteArray()
        }

        fun simple(pageCount: Int = 3): ByteArray {
            val t = TestPdf()
            t.pages(*Array(pageCount) { "/MediaBox [0 0 ${200 + it} ${300 + it}] /Contents ${3 + pageCount + it} 0 R" })
            for (i in 0 until pageCount) t.stream(3 + pageCount + i, "", "BT /F1 12 Tf (Page $i) Tj ET".toByteArray())
            t.obj(3 + 2 * pageCount, "<< /Title (Test \\(doc\\)) /Author <FEFF00E900E8> >>")
            return t.build("/Root 1 0 R /Info ${3 + 2 * pageCount} 0 R")
        }
    }
}
