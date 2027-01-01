package io.github.ziracode.pdflib

import io.github.ziracode.pdflib.internal.Navigation
import io.github.ziracode.pdflib.internal.TextEngine
import io.github.ziracode.pdflib.internal.TextSearch
import io.github.ziracode.pdflib.internal.PageTree
import io.github.ziracode.pdflib.internal.PdfArray
import io.github.ziracode.pdflib.internal.readBox
import io.github.ziracode.pdflib.internal.PdfDict
import io.github.ziracode.pdflib.internal.PdfFile
import io.github.ziracode.pdflib.internal.PdfNumber
import io.github.ziracode.pdflib.internal.PdfObject
import io.github.ziracode.pdflib.internal.PdfString
import io.github.ziracode.pdflib.internal.TextStrings
import java.io.Closeable
import java.io.File
import java.io.IOException

/**
 * An opened PDF. Opening reads only the cross-reference data and the page
 * tree root; pages and metadata are parsed on demand.
 *
 * Not thread-safe: use one instance from one thread at a time.
 * Every failure on bad input is a [PdfException].
 */
public class PdfDocument private constructor(
    private val file: PdfFile,
) : Closeable {
    private val tree = PageTree(file)

    /** PDF version from the header (for example `1.7`), or null if unreadable. */
    public val version: String? get() = file.version

    /** Number of pages. */
    public val pageCount: Int get() = guard { tree.count }

    /** True if the file is encrypted (and was opened with an accepted password, possibly the empty one). */
    public val isEncrypted: Boolean get() = file.security != null

    /**
     * True if an encrypted document was opened with its owner password, which
     * by convention lifts the [permissions]. False for unencrypted documents.
     */
    public val isOwnerAccess: Boolean get() = file.security?.ownerAccess == true

    /**
     * What the author allows, as stored in the file: [PdfPermissions.ALL] for
     * unencrypted documents. Only reported, never enforced by this library.
     */
    public val permissions: PdfPermissions
        get() = file.security?.let { PdfPermissions.fromFlags(it.permissionBits, it.revision) } ?: PdfPermissions.ALL

    /** Document information (`/Info`). Missing entries are null. */
    public val metadata: PdfMetadata
        get() = operation {
            val info = file.dictOf(file.trailer.map["Info"]) ?: return@operation PdfMetadata()
            PdfMetadata(
                title = text(info, "Title"),
                author = text(info, "Author"),
                subject = text(info, "Subject"),
                keywords = text(info, "Keywords"),
                creator = text(info, "Creator"),
                producer = text(info, "Producer"),
                creationDate = text(info, "CreationDate"),
                modificationDate = text(info, "ModDate"),
            )
        }

    /** Returns page [index] (zero-based). */
    public fun page(index: Int): PdfPage {
        if (index < 0 || index >= pageCount) throw IndexOutOfBoundsException("page $index of $pageCount")
        return operation {
            val node = tree.find(index)
            val media = box(node.inherited.mediaBox) ?: LETTER
            val crop = box(node.inherited.cropBox)?.let { intersect(it, media) } ?: media
            PdfPage(index, media, crop, rotation(node.inherited.rotate))
        }
    }

    private val navigation by lazy { Navigation(file, tree, { pageCount }, ::page) }

    /**
     * Clickable links of page [pageIndex] (zero-based), in displayed page
     * coordinates. Supports `/URI`, `/GoTo` and `/GoToR` actions and direct
     * `/Dest` entries, including named destinations. Links that cannot be
     * understood are left out; nothing in the PDF is ever executed.
     */
    public fun links(pageIndex: Int): List<PdfLink> {
        if (pageIndex < 0 || pageIndex >= pageCount) throw IndexOutOfBoundsException("page $pageIndex of $pageCount")
        return operation { navigation.links(pageIndex) }
    }

    /**
     * The bookmark tree (`/Outlines`), empty if the document has none.
     * Cycles are cut, and reading stops silently after
     * [PdfLimits.maxOutlineItems] entries.
     */
    public fun outline(): List<PdfOutlineItem> = operation { navigation.outline() }

    private val textEngine by lazy { TextEngine(file) }

    /**
     * Extracts the text of page [pageIndex]: lines with a box per character,
     * in displayed page coordinates. Returns an empty [PdfPageText] for pages
     * without text (scans without OCR). Pages that cannot be read give
     * whatever could be recovered. The last few pages are cached.
     */
    public fun text(pageIndex: Int): PdfPageText {
        if (pageIndex < 0 || pageIndex >= pageCount) throw IndexOutOfBoundsException("page $pageIndex of $pageCount")
        return operation { textEngine.pageText(page(pageIndex), tree.find(pageIndex)) }
    }

    /**
     * Searches page [pageIndex] for [query], ignoring case and accents, and
     * treating all kinds of space alike. Phrases that wrap over lines match.
     */
    public fun searchPage(pageIndex: Int, query: String, maxMatches: Int = DEFAULT_MAX_MATCHES): List<PdfSearchHit> =
        TextSearch.searchPage(text(pageIndex), query, maxMatches)

    /**
     * Lazily searches the whole document from [startPage]: pages are read only
     * as the sequence is consumed, so the first hits arrive quickly and the
     * caller can stop (or cancel) at any time. Stops after [maxMatches] hits.
     */
    public fun search(query: String, startPage: Int = 0, maxMatches: Int = DEFAULT_MAX_MATCHES): Sequence<PdfSearchHit> =
        sequence {
            var found = 0
            for (p in maxOf(0, startPage) until pageCount) {
                for (hit in searchPage(p, query, maxMatches - found)) {
                    yield(hit)
                    if (++found >= maxMatches) return@sequence
                }
            }
        }

    /** Runs one public operation: fresh inflate budget, every failure mapped to [PdfException]. */
    private inline fun <T> operation(block: () -> T): T {
        file.startOperation()
        return guard(block)
    }

    /** Closes the underlying [RandomAccessSource]. */
    override fun close() {
        file.source.close()
    }

    private fun text(d: PdfDict, key: String): String? =
        (file.get(d, key) as? PdfString)?.let { TextStrings.decode(it.bytes) }

    private fun box(o: PdfObject?): PdfBox? = readBox(file, o)

    private fun intersect(a: PdfBox, b: PdfBox): PdfBox? {
        val r = PdfBox(maxOf(a.left, b.left), maxOf(a.bottom, b.bottom), minOf(a.right, b.right), minOf(a.top, b.top))
        return if (r.width > 0 && r.height > 0) r else null
    }

    private fun rotation(o: PdfObject?): Int {
        val n = file.resolve(o) as? PdfNumber ?: return 0
        val deg = ((n.long % 360) + 360) % 360
        return if (deg % 90 == 0L) deg.toInt() else 0
    }

    /** Ways to open a document. */
    public companion object {
        private val LETTER = PdfBox(0.0, 0.0, 612.0, 792.0)
        private const val DEFAULT_MAX_MATCHES = 5000

        /**
         * Opens a PDF from [source]. The returned document owns the source and
         * closes it in [close]; if opening fails the source is left open.
         *
         * Encrypted files (standard security handler: RC4 40-128 bits, AES-128,
         * AES-256) open without a password when their user password is empty,
         * which is the common case for "protected" PDFs that only restrict
         * printing or copying.
         *
         * @param password the user or the owner password. With null (or empty), a file
         * that needs one fails with [PdfException.Code.ENCRYPTED]; with a
         * password that matches neither, with [PdfException.Code.WRONG_PASSWORD].
         * Other security handlers (certificates) fail with
         * [PdfException.Code.UNSUPPORTED].
         */
        @JvmStatic
        @JvmOverloads
        public fun open(
            source: RandomAccessSource,
            password: String? = null,
            limits: PdfLimits = PdfLimits(),
        ): PdfDocument = guard {
            val f = PdfFile(source, limits, password)
            f.open()
            PdfDocument(f)
        }

        /** Opens a PDF held in memory. */
        @JvmStatic
        @JvmOverloads
        public fun open(bytes: ByteArray, password: String? = null, limits: PdfLimits = PdfLimits()): PdfDocument =
            open(ByteArraySource(bytes), password, limits)

        /** Opens a PDF file; the file is closed again if opening fails. */
        @JvmStatic
        @JvmOverloads
        public fun open(file: File, password: String? = null, limits: PdfLimits = PdfLimits()): PdfDocument {
            val source = guard { FileSource(file) }
            try {
                return open(source, password, limits)
            } catch (e: Throwable) {
                source.close()
                throw e
            }
        }

        /** Maps anything unexpected to [PdfException], so callers see one exception type. */
        private inline fun <T> guard(block: () -> T): T = try {
            block()
        } catch (e: PdfException) {
            throw e
        } catch (e: IOException) {
            throw PdfException(PdfException.Code.IO_ERROR, e.message ?: "I/O error", e)
        } catch (e: StackOverflowError) {
            throw PdfException(PdfException.Code.CORRUPT, "structure too deeply nested", e)
        } catch (e: OutOfMemoryError) {
            throw PdfException(PdfException.Code.TOO_LARGE, "out of memory", e)
        } catch (e: RuntimeException) {
            throw PdfException(PdfException.Code.CORRUPT, "unexpected error: $e", e)
        }
    }
}
