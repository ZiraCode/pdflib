package io.github.ziracode.pdflib

import io.github.ziracode.pdflib.TestEncryption.Method
import io.github.ziracode.pdflib.internal.Crypto
import io.github.ziracode.pdflib.internal.PdfFile
import io.github.ziracode.pdflib.internal.PdfStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class EncryptionTest {

    private fun expectCode(code: PdfException.Code, block: () -> Unit) {
        try {
            block()
            fail("expected $code")
        } catch (e: PdfException) {
            assertEquals(code, e.code)
        }
    }

    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /** A page with text, a URI link, a bookmark and /Info, all encrypted with [enc]. */
    private fun sample(enc: TestEncryption, objStm: Boolean): ByteArray {
        val t = TestPdf()
        t.pages(
            "/MediaBox [0 0 612 792] /Contents 11 0 R /Annots [20 0 R] /Resources << /Font << /F1 10 0 R >> >>",
        )
        t.obj(1, "<< /Type /Catalog /Pages 2 0 R /Outlines 40 0 R >>")
        t.obj(10, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>")
        t.stream(11, "", "BT /F1 12 Tf 72 700 Td (Texto secreto) Tj ET".toByteArray(Charsets.ISO_8859_1))
        t.obj(20, "<< /Subtype /Link /Rect [72 690 200 720] /A << /S /URI /URI (https://example.com/a) >> >>")
        t.obj(40, "<< /First 41 0 R /Last 41 0 R /Count 1 >>")
        t.obj(41, "<< /Title (Capitulo uno) /Parent 40 0 R /Dest [3 0 R /Fit] >>")
        t.obj(50, "<< /Title (Documento cifrado) /Author <FEFF00E9> >>")
        val trailer = "/Root 1 0 R /Info 50 0 R"
        return if (objStm) t.buildXrefStream(true, trailer, enc) else t.build(trailer, enc)
    }

    private fun checkContent(doc: PdfDocument) {
        assertTrue(doc.isEncrypted)
        assertEquals("Texto secreto", doc.text(0).text)
        assertEquals("https://example.com/a", (doc.links(0).single().action as PdfAction.Uri).uri)
        assertEquals("Capitulo uno", doc.outline().single().title)
        assertEquals("Documento cifrado", doc.metadata.title)
        assertEquals("é", doc.metadata.author)
        assertEquals(1, doc.searchPage(0, "SECRETO").size)
    }

    @Test
    fun rc4AndAes_primitivesMatchPublishedVectors() {
        assertArrayEquals(hex("BBF316E8D940AF0AD3"), Crypto.rc4("Key".toByteArray(), "Plaintext".toByteArray()))
        assertArrayEquals(hex("45A01F645FC35B383552544B9BF5"), Crypto.rc4("Secret".toByteArray(), "Attack at dawn".toByteArray()))
        // NIST SP 800-38A, F.2.1 (AES-128 CBC) and F.2.5 (AES-256 CBC), first block
        val iv = hex("000102030405060708090a0b0c0d0e0f")
        val plain = hex("6bc1bee22e409f96e93d7e117393172a")
        assertArrayEquals(hex("7649abac8119b246cee98e9b12e9197d"), Crypto.aesCbc(true, hex("2b7e151628aed2a6abf7158809cf4f3c"), iv, plain))
        val k256 = hex("603deb1015ca71be2b73aef0857d77811f352c073b6108d72d9810a30914dff4")
        assertArrayEquals(hex("f58c4c04d6e5f1ba779eabfb5f7bfbd6"), Crypto.aesCbc(true, k256, iv, plain))
        assertArrayEquals(plain, Crypto.aesCbc(false, k256, iv, hex("f58c4c04d6e5f1ba779eabfb5f7bfbd6")))
    }

    @Test
    fun everyMethod_opensWithUserOrOwnerPassword_classicAndObjectStreams() {
        for (method in Method.values()) {
            for (objStm in listOf(false, true)) {
                val what = "$method objStm=$objStm"
                val pdf = sample(TestEncryption(method, user = "abc", owner = "Dueño"), objStm)
                PdfDocument.open(pdf, "abc").use { doc ->
                    checkContent(doc)
                    assertFalse(what, doc.isOwnerAccess)
                }
                PdfDocument.open(pdf, "Dueño").use { doc ->
                    checkContent(doc)
                    assertTrue(what, doc.isOwnerAccess)
                }
                expectCode(PdfException.Code.ENCRYPTED) { PdfDocument.open(pdf) }
                expectCode(PdfException.Code.ENCRYPTED) { PdfDocument.open(pdf, "") }
                expectCode(PdfException.Code.WRONG_PASSWORD) { PdfDocument.open(pdf, "abd") }
            }
        }
    }

    @Test
    fun emptyUserPassword_opensWithoutAsking_andWithAnyPassword() {
        for (method in Method.values()) {
            val pdf = sample(TestEncryption(method, user = "", owner = "secret", p = -4 and (1 shl 2).inv()), objStm = method == Method.AES_256)
            PdfDocument.open(pdf).use { doc ->
                checkContent(doc)
                assertFalse(doc.isOwnerAccess)
                assertFalse(doc.permissions.print)
                assertTrue(doc.permissions.copy)
            }
            // A wrong password still opens it as user: the document needs none.
            PdfDocument.open(pdf, "whatever").use { doc -> assertFalse(doc.isOwnerAccess) }
            PdfDocument.open(pdf, "secret").use { doc -> assertTrue(doc.isOwnerAccess) }
        }
    }

    @Test
    fun unencrypted_allowsEverything() {
        PdfDocument.open(TestPdf.simple(1), "ignored").use { doc ->
            assertFalse(doc.isEncrypted)
            assertFalse(doc.isOwnerAccess)
            assertEquals(PdfPermissions.ALL, doc.permissions)
        }
    }

    @Test
    fun permissionFlags_decode() {
        // -3904 = all of bits 1..12 clear except the reserved ones: nothing allowed
        val none = PdfPermissions.fromFlags(-3904, 3)
        assertEquals(PdfPermissions(false, false, false, false, false, false, false, false), none)
        assertEquals(PdfPermissions.ALL, PdfPermissions.fromFlags(-4, 3))
        // print allowed but only at low quality (bit 12 clear)
        val lowRes = PdfPermissions.fromFlags(-4 and (1 shl 11).inv(), 4)
        assertTrue(lowRes.print)
        assertFalse(lowRes.printHighQuality)
        // revision 2: bits 9-12 follow bits 3-6
        val r2 = PdfPermissions.fromFlags(-4 and (1 shl 4).inv(), 2) // copy off
        assertFalse(r2.copy)
        assertFalse(r2.extractForAccessibility)
        assertTrue(r2.fillForms)
    }

    @Test
    fun aes128_withoutMetadataEncryption_andIdentityCryptFilter() {
        val enc = TestEncryption(Method.AES_128, user = "", owner = "o", encryptMetadata = false)
        val t = TestPdf().pages("/MediaBox [0 0 100 100]")
        // Written raw (not through stream()) so that the data stays in clear text.
        t.obj(30, "<< /Length 5 /Filter [/Crypt] /DecodeParms [<< /Name /Identity >>] >>\nstream\nhello\nendstream")
        t.obj(31, "<< /Type /Metadata /Subtype /XML /Length 6 >>\nstream\n<x:x/>\nendstream")
        val file = PdfFile(ByteArraySource(t.build(enc = enc)), PdfLimits())
        file.open()
        assertEquals("hello", String(file.decodeStream(file.loadObject(30) as PdfStream)))
        assertEquals("<x:x/>", String(file.decodeStream(file.loadObject(31) as PdfStream)))
    }

    @Test
    fun unsupportedOrBrokenEncryption_failsCleanly() {
        val base = TestPdf().pages("/MediaBox [0 0 100 100]")
        fun open(encrypt: String) = PdfDocument.open(base.build("/Root 1 0 R /Encrypt $encrypt"))
        expectCode(PdfException.Code.UNSUPPORTED) { open("<< /Filter /Adobe.PubSec /V 4 /R 4 >>") }
        expectCode(PdfException.Code.UNSUPPORTED) { open("<< /Filter /Standard /V 3 /R 3 /O <00> /U <00> >>") }
        expectCode(PdfException.Code.UNSUPPORTED) {
            open("<< /Filter /Standard /V 4 /R 4 /CF << /X << /CFM /Foo >> >> /StmF /X /StrF /X /O <00> /U <00> >>")
        }
        expectCode(PdfException.Code.CORRUPT) { open("<< /Filter /Standard /V 2 /R 3 /O <00> /U <00> >>") }
        expectCode(PdfException.Code.CORRUPT) { open("<< /Filter /Standard /V 1 >>") }
        expectCode(PdfException.Code.CORRUPT) { open("<< /Filter /Standard /V 2 /R 3 /Length 12 >>") }
        expectCode(PdfException.Code.CORRUPT) { open("<< /Filter /Standard /V 5 /R 6 /O <00> /U <00> >>") }
    }

    @Test
    fun libreOffice_rc4WithUserAndOwnerPasswords() {
        val f = File("../corpus/libreoffice-encrypted.pdf")
        expectCode(PdfException.Code.ENCRYPTED) { PdfDocument.open(f) }
        expectCode(PdfException.Code.WRONG_PASSWORD) { PdfDocument.open(f, "Usuario") }
        for (pw in listOf("usuario", "propietario")) {
            PdfDocument.open(f, pw).use { doc ->
                assertEquals(12, doc.pageCount)
                assertEquals("Guía de la cafetería La Esquina", doc.metadata.title)
                assertEquals(listOf(0, 3, 8), doc.search("CAFE DE ESPECIALIDAD").map { it.pageIndex }.toList())
                assertEquals(pw == "propietario", doc.isOwnerAccess)
                assertFalse(doc.permissions.print)
                assertFalse(doc.permissions.copy)
            }
        }
    }

    /** Same checks as the plain `libreoffice-links.pdf`: strings in links and bookmarks must decrypt. */
    private fun checkLinksSample(doc: PdfDocument) {
        assertEquals(12, doc.pageCount)
        assertEquals(22, doc.links(0).count { it.action is PdfAction.GoTo })
        val uris = (0 until 12).flatMap { doc.links(it) }.mapNotNull { (it.action as? PdfAction.Uri)?.uri }
        assertEquals(setOf("https://example.com/prueba?a=1&b=2", "https://example.org/"), uris.toSet())
        assertEquals("Presentación", doc.outline().first().title)
        assertEquals("Guía de la cafetería La Esquina", doc.metadata.title)
        assertEquals(listOf(1, 4, 9), doc.search("CAFE DE ESPECIALIDAD").map { it.pageIndex }.toList())
    }

    @Test
    fun qpdf_aes256WithObjectStreams() {
        val f = File("../corpus/qpdf-aes256.pdf")
        expectCode(PdfException.Code.ENCRYPTED) { PdfDocument.open(f) }
        expectCode(PdfException.Code.WRONG_PASSWORD) { PdfDocument.open(f, "usuari") }
        PdfDocument.open(f, "usuario").use { doc ->
            checkLinksSample(doc)
            assertFalse(doc.isOwnerAccess)
            assertFalse(doc.permissions.print)
            assertTrue(doc.permissions.copy)
        }
        PdfDocument.open(f, "propietario").use { doc -> assertTrue(doc.isOwnerAccess) }
    }

    @Test
    fun qpdf_aes128WithoutUserPassword() {
        PdfDocument.open(File("../corpus/qpdf-aes128.pdf")).use { doc ->
            checkLinksSample(doc)
            assertTrue(doc.isEncrypted)
            assertFalse(doc.permissions.modify)
            assertFalse(doc.permissions.copy)
            assertTrue(doc.permissions.print)
        }
    }

    @Test
    fun libreOffice_restrictedWithoutUserPassword() {
        PdfDocument.open(File("../corpus/libreoffice-restricted.pdf")).use { doc ->
            assertTrue(doc.isEncrypted)
            assertFalse(doc.isOwnerAccess)
            assertEquals(12, doc.pageCount)
            assertTrue(doc.text(0).text.startsWith("Presentación"))
            assertTrue(doc.permissions.print)
            assertFalse(doc.permissions.printHighQuality)
            assertFalse(doc.permissions.modify)
            assertTrue(doc.permissions.copy)
        }
    }
}
