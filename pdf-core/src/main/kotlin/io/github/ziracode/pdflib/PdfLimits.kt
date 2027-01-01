package io.github.ziracode.pdflib

/**
 * Hard limits that keep hostile PDFs from exhausting memory or time.
 * Exceeding one throws [PdfException] with [PdfException.Code.TOO_LARGE]
 * (or treats the input as corrupt, where noted).
 */
public class PdfLimits(
    /** Highest object number accepted in a cross-reference section. */
    public val maxObjectNumber: Int = 8_000_000,
    /** Maximum nesting of arrays and dictionaries, and depth of the page tree. */
    public val maxNestingDepth: Int = 64,
    /** Maximum bytes a single stream may inflate to. */
    public val maxStreamBytes: Int = 64 * 1024 * 1024,
    /**
     * Maximum bytes inflated across all streams for one operation: opening,
     * or one call such as [PdfDocument.text] for a page, [PdfDocument.links]
     * or [PdfDocument.outline]. Reading many pages in a row is fine.
     */
    public val maxTotalInflatedBytes: Long = 512L * 1024 * 1024,
    /** Maximum raw (still encoded) bytes read for one stream. */
    public val maxRawStreamBytes: Int = 256 * 1024 * 1024,
    /** Maximum number of cross-reference sections followed through `/Prev`. */
    public val maxXrefSections: Int = 1000,
    /** Maximum number of pages. */
    public val maxPages: Int = 100_000,
    /** Maximum number of objects inside one object stream. */
    public val maxObjStmObjects: Int = 1_000_000,
    /** Maximum number of filters chained on one stream. */
    public val maxFilters: Int = 8,
    /** Maximum operators interpreted in one content stream. */
    public val maxOperatorsPerContentStream: Int = 5_000_000,
    /** Maximum number of outline (bookmark) entries read. */
    public val maxOutlineItems: Int = 100_000,
    /** Maximum number of annotations looked at on one page. */
    public val maxAnnotationsPerPage: Int = 50_000,
    /** Maximum nodes visited while searching a name tree for one destination. */
    public val maxNameTreeNodes: Int = 100_000,
    /** Maximum glyphs collected from one page when extracting text. */
    public val maxGlyphsPerPage: Int = 500_000,
    /** Maximum nesting of Form XObjects while extracting text. */
    public val maxFormDepth: Int = 12,
) {
    init {
        require(maxObjectNumber > 0 && maxNestingDepth > 0 && maxStreamBytes > 0)
        require(maxTotalInflatedBytes > 0 && maxRawStreamBytes > 0 && maxXrefSections > 0)
        require(maxPages > 0 && maxObjStmObjects > 0 && maxFilters > 0 && maxOperatorsPerContentStream > 0)
        require(maxOutlineItems > 0 && maxAnnotationsPerPage > 0 && maxNameTreeNodes > 0)
        require(maxGlyphsPerPage > 0 && maxFormDepth > 0)
    }
}
