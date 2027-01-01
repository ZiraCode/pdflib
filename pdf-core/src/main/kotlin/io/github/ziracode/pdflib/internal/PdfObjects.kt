package io.github.ziracode.pdflib.internal

import io.github.ziracode.pdflib.PdfException

internal fun corrupt(message: String): PdfException =
    PdfException(PdfException.Code.CORRUPT, message)

/** Base of everything the lexer can return (objects plus bare keywords and EOF). */
internal sealed class PdfObject

internal object PdfNull : PdfObject()

internal object PdfEof : PdfObject()

internal class PdfBool(val value: Boolean) : PdfObject()

internal class PdfNumber(val value: Double, val long: Long, val isInteger: Boolean) : PdfObject() {
    val int: Int get() = long.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
}

internal class PdfString(val bytes: ByteArray) : PdfObject()

internal class PdfName(val name: String) : PdfObject()

internal class PdfArray(val items: List<PdfObject>) : PdfObject()

internal class PdfDict(val map: Map<String, PdfObject>) : PdfObject()

/**
 * A stream: its dictionary and where its raw data starts in the file, plus the
 * number and generation of the object that holds it (needed to decrypt it).
 */
internal class PdfStream(val dict: PdfDict, val dataOffset: Long, val num: Int = -1, val gen: Int = 0) : PdfObject()

internal class PdfRef(val num: Int, val gen: Int) : PdfObject()

/** A bare keyword such as `obj`, `endobj`, `R`, or a content-stream operator. */
internal class PdfKeyword(val text: String) : PdfObject()
