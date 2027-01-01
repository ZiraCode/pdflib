package io.github.ziracode.pdflib

/**
 * What the author of an encrypted PDF allows (the `/P` flags of the
 * encryption dictionary). This library only reports them and never enforces
 * them; honoring them is up to the client. Unencrypted documents allow
 * everything ([ALL]).
 */
public data class PdfPermissions(
    /** Printing (possibly only at low quality, see [printHighQuality]). */
    val print: Boolean = true,
    /** Printing at full quality. */
    val printHighQuality: Boolean = true,
    /** Changing the document in other ways than the ones below. */
    val modify: Boolean = true,
    /** Copying or otherwise extracting text and graphics. */
    val copy: Boolean = true,
    /** Adding or changing annotations and filling forms. */
    val annotate: Boolean = true,
    /** Filling existing form fields, even if [annotate] is off. */
    val fillForms: Boolean = true,
    /** Extracting text and graphics for accessibility (screen readers). */
    val extractForAccessibility: Boolean = true,
    /** Inserting, rotating or deleting pages and changing bookmarks. */
    val assemble: Boolean = true,
) {
    /** Constants and decoding of the `/P` flags. */
    public companion object {
        /** Everything allowed. */
        @JvmField
        public val ALL: PdfPermissions = PdfPermissions()

        /** Decodes the `/P` flags of a standard security handler of revision [revision]. */
        internal fun fromFlags(p: Int, revision: Int): PdfPermissions {
            fun bit(n: Int) = (p shr (n - 1)) and 1 == 1
            val print = bit(3)
            val modify = bit(4)
            val copy = bit(5)
            val annotate = bit(6)
            // Revision 2 has only bits 3-6; later bits follow from them.
            if (revision < 3) return PdfPermissions(print, print, modify, copy, annotate, annotate, copy, modify)
            return PdfPermissions(print, print && bit(12), modify, copy, annotate, bit(9), bit(10), bit(11))
        }
    }
}
