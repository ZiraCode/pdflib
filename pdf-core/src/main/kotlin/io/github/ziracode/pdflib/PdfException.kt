package io.github.ziracode.pdflib

/**
 * The only exception type the library throws for bad input. Hostile or damaged
 * PDFs must never surface anything else.
 */
public class PdfException(
    /** What went wrong, in a form clients can map to their own errors. */
    public val code: Code,
    message: String,
    cause: Throwable? = null,
) : Exception("$code: $message", cause) {

    /** Failure categories. */
    public enum class Code {
        /** The document is encrypted and needs a password: ask the user and open it again. */
        ENCRYPTED,

        /** A password was given but it matches neither the user nor the owner password. */
        WRONG_PASSWORD,

        /** The file is not a PDF or is damaged beyond repair. */
        CORRUPT,

        /** A configured [PdfLimits] value was exceeded. */
        TOO_LARGE,

        /** The file uses a feature this library does not support. */
        UNSUPPORTED,

        /** The underlying [RandomAccessSource] failed. */
        IO_ERROR,
    }
}
