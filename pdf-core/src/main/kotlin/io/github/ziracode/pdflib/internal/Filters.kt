package io.github.ziracode.pdflib.internal

import io.github.ziracode.pdflib.PdfException
import io.github.ziracode.pdflib.PdfLimits
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** Counts bytes inflated across a whole document. */
internal class Budget(private val limits: PdfLimits) {
    private var total = 0L

    /** Starts a new operation with the whole allowance. */
    fun reset() {
        total = 0
    }

    fun charge(n: Int) {
        total += n
        if (total > limits.maxTotalInflatedBytes) {
            throw PdfException(PdfException.Code.TOO_LARGE, "inflated data exceeds document limit")
        }
    }
}

/** A growable output that refuses to grow past [max] bytes. */
internal class LimitedOut(private val max: Int) {
    private var buf = ByteArray(1024)
    var size = 0
        private set

    private fun ensure(extra: Int) {
        if (size.toLong() + extra > max) {
            throw PdfException(PdfException.Code.TOO_LARGE, "stream inflates past $max bytes")
        }
        if (size + extra > buf.size) {
            val want = maxOf(size + extra, minOf(buf.size.toLong() * 2, max.toLong()).toInt())
            buf = buf.copyOf(want)
        }
    }

    fun write(b: Int) {
        ensure(1)
        buf[size++] = b.toByte()
    }

    fun write(src: ByteArray, off: Int, len: Int) {
        ensure(len)
        System.arraycopy(src, off, buf, size, len)
        size += len
    }

    fun toByteArray(): ByteArray = buf.copyOf(size)
}

/** Stream decoders: Flate, LZW, ASCII85, ASCIIHex, RunLength and the predictors. */
internal object Filters {

    fun isImageFilter(name: String): Boolean = when (name) {
        "DCTDecode", "DCT", "JPXDecode", "JBIG2Decode", "CCITTFaxDecode", "CCF" -> true
        else -> false
    }

    /** Applies one named filter. Image filters and unknown names are UNSUPPORTED. */
    fun decode(
        name: String,
        input: ByteArray,
        parms: Parms,
        limits: PdfLimits,
        budget: Budget,
    ): ByteArray {
        val out = LimitedOut(limits.maxStreamBytes)
        val result: ByteArray = when (name) {
            "FlateDecode", "Fl" -> {
                flate(input, out)
                predictor(out.toByteArray(), parms)
            }
            "LZWDecode", "LZW" -> {
                lzw(input, parms.earlyChange, out)
                predictor(out.toByteArray(), parms)
            }
            "ASCII85Decode", "A85" -> {
                ascii85(input, out)
                out.toByteArray()
            }
            "ASCIIHexDecode", "AHx" -> {
                asciiHex(input, out)
                out.toByteArray()
            }
            "RunLengthDecode", "RL" -> {
                runLength(input, out)
                out.toByteArray()
            }
            "Crypt" -> input
            else -> throw PdfException(PdfException.Code.UNSUPPORTED, "filter $name")
        }
        budget.charge(result.size)
        return result
    }

    /** Predictor parameters of a `/DecodeParms` dictionary. */
    class Parms(
        val predictor: Int = 1,
        val colors: Int = 1,
        val bitsPerComponent: Int = 8,
        val columns: Int = 1,
        val earlyChange: Int = 1,
    )

    fun flate(input: ByteArray, out: LimitedOut) {
        val inflater = Inflater()
        try {
            inflater.setInput(input)
            val tmp = ByteArray(8192)
            while (!inflater.finished()) {
                val n = try {
                    inflater.inflate(tmp)
                } catch (e: DataFormatException) {
                    break // damaged data: keep what was recovered
                }
                if (n == 0) break // needs input or a dictionary: nothing more to get
                out.write(tmp, 0, n)
            }
        } finally {
            inflater.end()
        }
    }

    fun lzw(input: ByteArray, earlyChange: Int, out: LimitedOut) {
        val prefix = IntArray(4096)
        val suffix = ByteArray(4096)
        val len = IntArray(4096)
        for (i in 0 until 256) {
            suffix[i] = i.toByte()
            len[i] = 1
        }
        val tmp = ByteArray(4097)
        var next = 258
        var codeLen = 9
        var prev = -1
        var bitBuf = 0
        var bitCount = 0
        var pos = 0

        fun expand(code: Int): Int {
            val n = len[code]
            var c = code
            for (i in n - 1 downTo 0) {
                tmp[i] = suffix[c]
                c = prefix[c]
            }
            return n
        }

        while (true) {
            while (bitCount < codeLen && pos < input.size) {
                bitBuf = (bitBuf shl 8) or (input[pos++].toInt() and 0xFF)
                bitCount += 8
            }
            if (bitCount < codeLen) break
            val code = (bitBuf shr (bitCount - codeLen)) and ((1 shl codeLen) - 1)
            bitCount -= codeLen
            bitBuf = bitBuf and ((1 shl bitCount) - 1)
            if (code == 256) {
                next = 258
                codeLen = 9
                prev = -1
                continue
            }
            if (code == 257) break
            if (prev == -1) {
                if (code >= 256) break
                out.write(code)
                prev = code
                continue
            }
            val n: Int
            if (code < next) {
                n = expand(code)
            } else if (code == next) {
                val pn = expand(prev)
                tmp[pn] = tmp[0]
                n = pn + 1
            } else {
                break
            }
            out.write(tmp, 0, n)
            if (next < 4096) {
                prefix[next] = prev
                suffix[next] = tmp[0]
                len[next] = len[prev] + 1
                next++
            }
            codeLen = when {
                next + earlyChange >= 2048 -> 12
                next + earlyChange >= 1024 -> 11
                next + earlyChange >= 512 -> 10
                else -> 9
            }
            prev = code
        }
    }

    fun ascii85(input: ByteArray, out: LimitedOut) {
        var group = 0L
        var count = 0
        for (b in input) {
            val c = b.toInt() and 0xFF
            if (isWhitespace(c)) continue
            if (c == '~'.code) break
            if (c == 'z'.code && count == 0) {
                for (i in 0 until 4) out.write(0)
                continue
            }
            if (c < '!'.code || c > 'u'.code) continue
            group = group * 85 + (c - '!'.code)
            count++
            if (count == 5) {
                writeGroup(group, 4, out)
                group = 0
                count = 0
            }
        }
        if (count > 1) {
            for (i in count until 5) group = group * 85 + 84
            writeGroup(group, count - 1, out)
        }
    }

    private fun writeGroup(group: Long, bytes: Int, out: LimitedOut) {
        val g = group and 0xFFFFFFFFL
        for (i in 0 until bytes) out.write(((g shr (24 - 8 * i)) and 0xFF).toInt())
    }

    fun asciiHex(input: ByteArray, out: LimitedOut) {
        var high = -1
        for (b in input) {
            val c = b.toInt() and 0xFF
            if (c == '>'.code) break
            val h = when (c) {
                in '0'.code..'9'.code -> c - '0'.code
                in 'a'.code..'f'.code -> c - 'a'.code + 10
                in 'A'.code..'F'.code -> c - 'A'.code + 10
                else -> -1
            }
            if (h < 0) continue
            if (high < 0) {
                high = h
            } else {
                out.write(high * 16 + h)
                high = -1
            }
        }
        if (high >= 0) out.write(high * 16)
    }

    fun runLength(input: ByteArray, out: LimitedOut) {
        var i = 0
        while (i < input.size) {
            val n = input[i++].toInt() and 0xFF
            if (n == 128) break
            if (n < 128) {
                val count = minOf(n + 1, input.size - i)
                out.write(input, i, count)
                i += count
            } else {
                if (i >= input.size) break
                val b = input[i++].toInt()
                for (k in 0 until 257 - n) out.write(b)
            }
        }
    }

    fun predictor(data: ByteArray, p: Parms): ByteArray {
        if (p.predictor <= 1) return data
        if (p.colors !in 1..32 || p.bitsPerComponent !in intArrayOf(1, 2, 4, 8, 16) || p.columns < 1) {
            throw corrupt("bad predictor parameters")
        }
        val rowBits = p.colors.toLong() * p.bitsPerComponent * p.columns
        val rowBytes = (rowBits + 7) / 8
        if (rowBytes > (1 shl 28)) throw corrupt("predictor row too large")
        return when {
            p.predictor >= 10 -> pngPredictor(data, p, rowBytes.toInt())
            p.predictor == 2 -> tiffPredictor(data, p, rowBytes.toInt())
            else -> data
        }
    }

    private fun pngPredictor(data: ByteArray, p: Parms, rb: Int): ByteArray {
        val bpp = maxOf(1, (p.colors * p.bitsPerComponent + 7) / 8)
        val stride = rb + 1
        val rows = (data.size + stride - 1) / stride
        val out = ByteArray(rows * rb)
        var total = 0
        for (row in 0 until rows) {
            val base = row * stride
            val n = minOf(rb, data.size - base - 1)
            if (n <= 0) break
            val filter = data[base].toInt() and 0xFF
            val off = row * rb
            System.arraycopy(data, base + 1, out, off, n)
            for (i in 0 until n) {
                val raw = out[off + i].toInt() and 0xFF
                val a = if (i >= bpp) out[off + i - bpp].toInt() and 0xFF else 0
                val b = if (row > 0) out[off - rb + i].toInt() and 0xFF else 0
                val c = if (row > 0 && i >= bpp) out[off - rb + i - bpp].toInt() and 0xFF else 0
                val v = when (filter) {
                    1 -> raw + a
                    2 -> raw + b
                    3 -> raw + (a + b) / 2
                    4 -> raw + paeth(a, b, c)
                    else -> raw
                }
                out[off + i] = v.toByte()
            }
            total = off + n
        }
        return if (total == out.size) out else out.copyOf(total)
    }

    private fun paeth(a: Int, b: Int, c: Int): Int {
        val p = a + b - c
        val pa = Math.abs(p - a)
        val pb = Math.abs(p - b)
        val pc = Math.abs(p - c)
        return if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c
    }

    private fun tiffPredictor(data: ByteArray, p: Parms, rb: Int): ByteArray {
        val out = data.copyOf()
        val rows = (out.size + rb - 1) / rb
        for (row in 0 until rows) {
            val off = row * rb
            val end = minOf(off + rb, out.size)
            when (p.bitsPerComponent) {
                8 -> for (i in off + p.colors until end) {
                    out[i] = (out[i] + out[i - p.colors]).toByte()
                }
                16 -> {
                    var i = off + 2 * p.colors
                    while (i + 1 < end) {
                        val prevV = ((out[i - 2 * p.colors].toInt() and 0xFF) shl 8) or
                            (out[i - 2 * p.colors + 1].toInt() and 0xFF)
                        val cur = ((out[i].toInt() and 0xFF) shl 8) or (out[i + 1].toInt() and 0xFF)
                        val sum = prevV + cur
                        out[i] = (sum shr 8).toByte()
                        out[i + 1] = sum.toByte()
                        i += 2
                    }
                }
                else -> {} // 1, 2 and 4 bits per component: left as is
            }
        }
        return out
    }
}
