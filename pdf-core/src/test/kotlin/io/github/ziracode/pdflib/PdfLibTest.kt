package io.github.ziracode.pdflib

import org.junit.Assert.assertEquals
import org.junit.Test

class PdfLibTest {
    @Test
    fun versionMatchesPublishedCoordinates() {
        assertEquals(System.getProperty("pdflib.project.version"), PdfLib.VERSION)
    }
}
