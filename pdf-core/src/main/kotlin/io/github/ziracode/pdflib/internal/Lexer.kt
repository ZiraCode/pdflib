package io.github.ziracode.pdflib.internal

import io.github.ziracode.pdflib.PdfLimits
import io.github.ziracode.pdflib.RandomAccessSource
import java.io.ByteArrayOutputStream

internal fun isWhitespace(c: Int): Boolean =
    c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32

internal fun isDelimiter(c: Int): Boolean = when (c) {
    '('.code, ')'.code, '<'.code, '>'.code, '['.code, ']'.code,
    '{'.code, '}'.code, '/'.code, '%'.code -> true
    else -> false
}

internal fun isRegular(c: Int): Boolean = c >= 0 && !isWhitespace(c) && !isDelimiter(c)

private fun isDigit(c: Int): Boolean = c >= '0'.code && c <= '9'.code

private fun hexValue(c: Int): Int = when (c) {
    in '0'.code..'9'.code -> c - '0'.code
    in 'a'.code..'f'.code -> c - 'a'.code + 10
    in 'A'.code..'F'.code -> c - 'A'.code + 10
    else -> -1
}

/**
 * Tokenizer and object parser over a [RandomAccessSource]. One instance keeps
 * a single 8 KB block cache, so create one per independent read.
 */
internal class Lexer(
    private val src: RandomAccessSource,
    private val limits: PdfLimits,
    var pos: Long = 0L,
) {
    private val buf = ByteArray(BLOCK)
    private var bufStart = -1L
    private var bufLen = 0
    val length: Long = src.length

    fun byteAt(p: Long): Int {
        if (p < 0 || p >= length) return -1
        if (bufStart < 0 || p < bufStart || p >= bufStart + bufLen) load(p)
        val i = p - bufStart
        return if (i < bufLen) buf[i.toInt()].toInt() and 0xFF else -1
    }

    private fun load(p: Long) {
        bufStart = p - p % BLOCK
        var n = 0
        while (n < BLOCK) {
            val r = src.read(bufStart + n, buf, n, BLOCK - n)
            if (r <= 0) break
            n += r
        }
        bufLen = n
    }

    /** True if the bytes at [at] spell [word] (no boundary check). */
    fun matches(word: String, at: Long = pos): Boolean {
        for (i in word.indices) if (byteAt(at + i) != word[i].code) return false
        return true
    }

    fun skipWhitespace() {
        while (true) {
            val c = byteAt(pos)
            if (c < 0) return
            if (isWhitespace(c)) {
                pos++
            } else if (c == '%'.code) {
                while (true) {
                    val d = byteAt(pos)
                    if (d < 0 || d == 10 || d == 13) break
                    pos++
                }
            } else {
                return
            }
        }
    }

    /**
     * Reads the next object. Keywords come back as [PdfKeyword] (including the
     * closers `]`, `>>`, `}`), end of input as [PdfEof]. With [allowRefs],
     * `n g R` is folded into a [PdfRef].
     */
    fun readObject(allowRefs: Boolean = true, depth: Int = 0): PdfObject {
        if (depth > limits.maxNestingDepth) throw corrupt("nesting too deep")
        skipWhitespace()
        val c = byteAt(pos)
        if (c < 0) return PdfEof
        return when (c) {
            '/'.code -> {
                pos++
                PdfName(readNameBody())
            }
            '('.code -> readLiteralString()
            '<'.code -> if (byteAt(pos + 1) == '<'.code) {
                pos += 2
                readDict(depth)
            } else {
                readHexString()
            }
            '['.code -> {
                pos++
                readArray(depth)
            }
            '>'.code -> if (byteAt(pos + 1) == '>'.code) {
                pos += 2
                PdfKeyword(">>")
            } else {
                pos++
                PdfKeyword(">")
            }
            ']'.code, ')'.code, '{'.code, '}'.code -> {
                pos++
                PdfKeyword(c.toChar().toString())
            }
            else -> {
                val token = readToken()
                if (token.isEmpty()) {
                    pos++
                    throw corrupt("unexpected byte")
                }
                val obj = classify(token)
                if (allowRefs && obj is PdfNumber && obj.isInteger &&
                    obj.long in 0..Int.MAX_VALUE.toLong()
                ) {
                    tryRefTail(obj.long.toInt()) ?: obj
                } else {
                    obj
                }
            }
        }
    }

    private fun readToken(): String {
        val sb = StringBuilder()
        while (true) {
            val c = byteAt(pos)
            if (!isRegular(c)) break
            if (sb.length > MAX_TOKEN) throw corrupt("token too long")
            sb.append(c.toChar())
            pos++
        }
        return sb.toString()
    }

    /** After an integer, tries to read `gen R`; restores the position if absent. */
    private fun tryRefTail(num: Int): PdfRef? {
        val save = pos
        skipWhitespace()
        if (!isDigit(byteAt(pos))) {
            pos = save
            return null
        }
        var gen = 0L
        var digits = 0
        while (isDigit(byteAt(pos))) {
            gen = gen * 10 + (byteAt(pos) - '0'.code)
            if (++digits > 10) {
                pos = save
                return null
            }
            pos++
        }
        if (!isWhitespace(byteAt(pos)) || gen > Int.MAX_VALUE) {
            pos = save
            return null
        }
        skipWhitespace()
        if (byteAt(pos) == 'R'.code && !isRegular(byteAt(pos + 1))) {
            pos++
            return PdfRef(num, gen.toInt())
        }
        pos = save
        return null
    }

    private fun classify(s: String): PdfObject {
        when (s) {
            "true" -> return PdfBool(true)
            "false" -> return PdfBool(false)
            "null" -> return PdfNull
        }
        return parseNumber(s) ?: PdfKeyword(s)
    }

    private fun readNameBody(): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val c = byteAt(pos)
            if (!isRegular(c)) break
            if (out.size() > MAX_TOKEN) throw corrupt("name too long")
            if (c == '#'.code) {
                val h1 = hexValue(byteAt(pos + 1))
                val h2 = hexValue(byteAt(pos + 2))
                if (h1 >= 0 && h2 >= 0) {
                    out.write(h1 * 16 + h2)
                    pos += 3
                    continue
                }
            }
            out.write(c)
            pos++
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    private fun readLiteralString(): PdfString {
        pos++ // (
        val out = ByteArrayOutputStream()
        var nesting = 1
        while (true) {
            val c = byteAt(pos)
            if (c < 0) throw corrupt("unterminated string")
            pos++
            when (c) {
                '('.code -> {
                    nesting++
                    out.write(c)
                }
                ')'.code -> {
                    if (--nesting == 0) return PdfString(out.toByteArray())
                    out.write(c)
                }
                '\\'.code -> readEscape(out)
                13 -> {
                    if (byteAt(pos) == 10) pos++
                    out.write(10)
                }
                else -> out.write(c)
            }
        }
    }

    private fun readEscape(out: ByteArrayOutputStream) {
        val e = byteAt(pos)
        if (e < 0) throw corrupt("unterminated string")
        pos++
        when (e) {
            'n'.code -> out.write(10)
            'r'.code -> out.write(13)
            't'.code -> out.write(9)
            'b'.code -> out.write(8)
            'f'.code -> out.write(12)
            13 -> if (byteAt(pos) == 10) pos++
            10 -> {}
            in '0'.code..'7'.code -> {
                var v = e - '0'.code
                var n = 1
                while (n < 3) {
                    val d = byteAt(pos)
                    if (d < '0'.code || d > '7'.code) break
                    v = v * 8 + (d - '0'.code)
                    pos++
                    n++
                }
                out.write(v and 0xFF)
            }
            else -> out.write(e)
        }
    }

    private fun readHexString(): PdfString {
        pos++ // <
        val out = ByteArrayOutputStream()
        var high = -1
        while (true) {
            val c = byteAt(pos)
            if (c < 0) throw corrupt("unterminated hex string")
            pos++
            if (c == '>'.code) break
            val h = hexValue(c)
            if (h < 0) continue
            if (high < 0) {
                high = h
            } else {
                out.write(high * 16 + h)
                high = -1
            }
        }
        if (high >= 0) out.write(high * 16)
        return PdfString(out.toByteArray())
    }

    private fun readArray(depth: Int): PdfArray {
        val items = ArrayList<PdfObject>()
        while (true) {
            val o = readObject(true, depth + 1)
            when {
                o is PdfEof -> throw corrupt("unterminated array")
                o is PdfKeyword && o.text == "]" -> return PdfArray(items)
                o is PdfKeyword -> throw corrupt("keyword ${o.text} in array")
                else -> items.add(o)
            }
        }
    }

    private fun readDict(depth: Int): PdfDict {
        val map = LinkedHashMap<String, PdfObject>()
        while (true) {
            val key = readObject(false, depth + 1)
            if (key is PdfEof) throw corrupt("unterminated dictionary")
            if (key is PdfKeyword) {
                if (key.text == ">>") return PdfDict(map)
                throw corrupt("keyword ${key.text} in dictionary")
            }
            if (key !is PdfName) continue // tolerate stray values
            val value = readObject(true, depth + 1)
            when {
                value is PdfEof -> throw corrupt("unterminated dictionary")
                value is PdfKeyword && value.text == ">>" -> {
                    map[key.name] = PdfNull
                    return PdfDict(map)
                }
                value is PdfKeyword -> throw corrupt("keyword ${value.text} in dictionary")
                else -> map[key.name] = value
            }
        }
    }

    /**
     * If the next keyword is `stream`, positions after its end-of-line and
     * returns the data offset; otherwise leaves [pos] unchanged.
     */
    fun tryStreamStart(): Long? {
        val save = pos
        skipWhitespace()
        if (matches("stream") && !isRegular(byteAt(pos + 6))) {
            var p = pos + 6
            while (byteAt(p) == 32) p++
            if (byteAt(p) == 13) {
                p++
                if (byteAt(p) == 10) p++
            } else if (byteAt(p) == 10) {
                p++
            }
            pos = p
            return p
        }
        pos = save
        return null
    }

    companion object {
        private const val BLOCK = 8192
        private const val MAX_TOKEN = 1 shl 20

        fun parseNumber(s: String): PdfNumber? {
            var i = 0
            var negative = false
            while (i < s.length && (s[i] == '+' || s[i] == '-')) {
                if (s[i] == '-') negative = true
                i++
            }
            if (i >= s.length) return null
            var dots = 0
            var digits = 0
            for (j in i until s.length) {
                val ch = s[j]
                if (ch == '.') dots++ else if (ch in '0'..'9') digits++ else return null
            }
            if (dots > 1 || digits == 0) return null
            val body = s.substring(i)
            if (dots == 0) {
                val l = body.toLongOrNull()
                if (l != null) {
                    val v = if (negative) -l else l
                    return PdfNumber(v.toDouble(), v, true)
                }
            }
            val d = body.toDoubleOrNull() ?: return null
            val v = if (negative) -d else d
            return PdfNumber(v, if (v.isFinite()) v.toLong() else 0L, false)
        }
    }
}
