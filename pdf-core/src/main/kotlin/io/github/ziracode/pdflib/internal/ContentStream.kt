package io.github.ziracode.pdflib.internal

import io.github.ziracode.pdflib.ByteArraySource
import io.github.ziracode.pdflib.PdfException
import io.github.ziracode.pdflib.PdfLimits

/** Splits a decoded content stream into operators with their operands. */
internal object ContentStream {
    private const val MAX_OPERANDS = 512

    /**
     * Calls [onOp] for every operator. [budget] holds the operators still
     * allowed (shared with nested streams); when it runs out, interpretation
     * stops silently and what was read so far stands.
     */
    fun run(data: ByteArray, limits: PdfLimits, budget: IntArray, onOp: (String, List<PdfObject>) -> Unit) {
        val lx = Lexer(ByteArraySource(data), limits)
        val args = ArrayList<PdfObject>()
        while (true) {
            val before = lx.pos
            val o = try {
                lx.readObject(false)
            } catch (e: PdfException) {
                if (lx.pos <= before) lx.pos = before + 1
                args.clear()
                continue
            }
            when (o) {
                is PdfEof -> return
                is PdfKeyword -> {
                    if (o.text == "BI") {
                        skipInlineImage(lx)
                    } else {
                        if (--budget[0] < 0) return
                        onOp(o.text, args)
                    }
                    args.clear()
                }
                else -> if (args.size < MAX_OPERANDS) args.add(o)
            }
        }
    }

    /** Positioned right after `BI`: skips the dictionary, `ID`, the binary data and `EI`. */
    private fun skipInlineImage(lx: Lexer) {
        while (true) {
            val before = lx.pos
            val o = try {
                lx.readObject(false)
            } catch (e: PdfException) {
                if (lx.pos <= before) lx.pos = before + 1
                continue
            }
            if (o is PdfEof) return
            if (o is PdfKeyword && o.text == "ID") break
        }
        if (isWhitespace(lx.byteAt(lx.pos))) lx.pos++
        var p = lx.pos
        while (true) {
            val c = lx.byteAt(p)
            if (c < 0) {
                lx.pos = p
                return
            }
            if (c == 'E'.code && lx.byteAt(p + 1) == 'I'.code && p > lx.pos &&
                isWhitespace(lx.byteAt(p - 1)) && (lx.byteAt(p + 2) < 0 || isWhitespace(lx.byteAt(p + 2)))
            ) {
                lx.pos = p + 2
                return
            }
            p++
        }
    }
}
