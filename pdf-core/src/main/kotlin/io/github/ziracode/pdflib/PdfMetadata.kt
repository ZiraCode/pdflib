package io.github.ziracode.pdflib

/**
 * Document information from the `/Info` dictionary (XMP is ignored).
 * Dates are returned as stored (for example `D:20240131120000Z`); this
 * library does not parse them.
 */
public data class PdfMetadata(
    val title: String? = null,
    val author: String? = null,
    val subject: String? = null,
    val keywords: String? = null,
    val creator: String? = null,
    val producer: String? = null,
    val creationDate: String? = null,
    val modificationDate: String? = null,
)
