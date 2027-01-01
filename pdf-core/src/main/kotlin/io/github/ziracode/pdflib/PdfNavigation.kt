package io.github.ziracode.pdflib

/**
 * A rectangle in the coordinates of a displayed page: points (1/72 inch),
 * origin at the top-left corner, y growing downwards, with the page's CropBox
 * and rotation already applied. Always `left <= right` and `top <= bottom`.
 */
public data class PdfRect(
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
) {
    /** Horizontal extent. */
    public val width: Double get() = right - left

    /** Vertical extent. */
    public val height: Double get() = bottom - top
}

/** How a destination asks the viewer to fit the page (PDF 32000 §12.3.2.2). */
public enum class PdfDestinationKind { XYZ, FIT, FIT_H, FIT_V, FIT_R, FIT_B, FIT_BH, FIT_BV }

/**
 * A place inside this document. [x] and [y] are the target point in displayed
 * page coordinates (origin top-left, y down) or null when the destination
 * leaves them unspecified (for example plain `Fit`). [zoom] is only set for
 * [PdfDestinationKind.XYZ] and is null when the viewer should keep its zoom.
 */
public data class PdfDestination(
    val pageIndex: Int,
    val kind: PdfDestinationKind = PdfDestinationKind.XYZ,
    val x: Double? = null,
    val y: Double? = null,
    val zoom: Double? = null,
)

/**
 * What a link or bookmark does. The library never performs actions: the
 * client decides what to do with them. Actions of other kinds (JavaScript,
 * Launch, ...) are not exposed at all.
 */
public sealed class PdfAction {
    /** Jump to [destination] in this document. */
    public data class GoTo(val destination: PdfDestination) : PdfAction()

    /** Open [uri]. Not validated: check the scheme before opening it. */
    public data class Uri(val uri: String) : PdfAction()

    /**
     * Open another file ([fileName], as written in the PDF) at page
     * [pageIndex] (zero-based) or at [namedDestination]; both may be null.
     */
    public data class GoToRemote(
        val fileName: String?,
        val pageIndex: Int?,
        val namedDestination: String?,
    ) : PdfAction()
}

/** A clickable region of a page. */
public data class PdfLink(
    /** Region in displayed page coordinates. */
    val bounds: PdfRect,
    val action: PdfAction,
)

/** One bookmark of the document outline. */
public data class PdfOutlineItem(
    val title: String,
    /** Where it goes, or null if the entry has no usable destination. */
    val action: PdfAction?,
    val children: List<PdfOutlineItem>,
    /** False if the PDF asks for this entry to start collapsed. */
    val isOpen: Boolean,
)
