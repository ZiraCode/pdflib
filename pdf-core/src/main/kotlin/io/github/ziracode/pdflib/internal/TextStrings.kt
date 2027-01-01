package io.github.ziracode.pdflib.internal

/** Decoding of PDF "text strings" (PDFDocEncoding, UTF-16 with BOM, UTF-8 with BOM). */
internal object TextStrings {

    // PDFDocEncoding differs from Latin-1 in 0x80..0x9E and 0xA0.
    private val SPECIAL = charArrayOf(
        '•', '†', '‡', '…', '—', '–', 'ƒ', '⁄',
        '‹', '›', '−', '‰', '„', '“', '”', '‘',
        '’', '‚', '™', 'ﬁ', 'ﬂ', 'Ł', 'Œ', 'Š',
        'Ÿ', 'Ž', 'ı', 'ł', 'œ', 'š', 'ž',
    )

    fun decode(b: ByteArray): String {
        if (b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) {
            return String(b, 2, b.size - 2, Charsets.UTF_16BE)
        }
        if (b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) {
            return String(b, 2, b.size - 2, Charsets.UTF_16LE)
        }
        if (b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()) {
            return String(b, 3, b.size - 3, Charsets.UTF_8)
        }
        val sb = StringBuilder(b.size)
        for (x in b) {
            val c = x.toInt() and 0xFF
            sb.append(
                when {
                    c in 0x80..0x9E -> SPECIAL[c - 0x80]
                    c == 0xA0 -> '€'
                    else -> c.toChar()
                },
            )
        }
        return sb.toString()
    }
}
