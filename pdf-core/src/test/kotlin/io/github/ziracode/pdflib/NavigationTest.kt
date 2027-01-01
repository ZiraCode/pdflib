package io.github.ziracode.pdflib

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationTest {
    private fun link(rect: String, body: String) = "<< /Type /Annot /Subtype /Link /Rect [$rect] $body >>"

    /** Three pages (objects 3, 4, 5); [extra] objects are added by the caller before building. */
    private fun doc(
        catalogExtra: String = "",
        page0: String = "",
        build: TestPdf.() -> Unit = {},
    ): PdfDocument {
        val t = TestPdf()
        t.pages(
            "/MediaBox [0 0 612 792] $page0",
            "/MediaBox [0 0 612 792]",
            "/MediaBox [0 0 612 792]",
        )
        t.obj(1, "<< /Type /Catalog /Pages 2 0 R $catalogExtra >>")
        return PdfDocument.open(t.apply(build).build())
    }

    @Test
    fun gotoLink_withXyzDestination_mapsToTopLeftCoordinates() {
        val d = doc(page0 = "/Annots [20 0 R]") {
            obj(20, link("100 600 200 620", "/A << /S /GoTo /D [4 0 R /XYZ 72 700 0] >>"))
        }
        val links = d.links(0)
        assertEquals(1, links.size)
        val l = links[0]
        assertEquals(PdfRect(100.0, 172.0, 200.0, 192.0), l.bounds)
        val dest = (l.action as PdfAction.GoTo).destination
        assertEquals(PdfDestination(1, PdfDestinationKind.XYZ, 72.0, 92.0, null), dest)
    }

    @Test
    fun directDest_andFitVariants() {
        val d = doc(page0 = "/Annots [20 0 R 21 0 R 22 0 R 23 0 R]") {
            obj(20, link("0 0 10 10", "/Dest [5 0 R /Fit]"))
            obj(21, link("0 0 10 10", "/Dest [5 0 R /FitH 500]"))
            obj(22, link("0 0 10 10", "/Dest [5 0 R /FitV 30]"))
            obj(23, link("0 0 10 10", "/Dest [5 0 R /FitR 10 20 110 220]"))
        }
        val dests = d.links(0).map { (it.action as PdfAction.GoTo).destination }
        assertEquals(PdfDestination(2, PdfDestinationKind.FIT), dests[0])
        assertEquals(PdfDestination(2, PdfDestinationKind.FIT_H, null, 292.0), dests[1])
        assertEquals(PdfDestination(2, PdfDestinationKind.FIT_V, 30.0, null), dests[2])
        assertEquals(PdfDestination(2, PdfDestinationKind.FIT_R, 10.0, 572.0), dests[3])
    }

    @Test
    fun uriAndRemoteActions() {
        val d = doc(page0 = "/Annots [20 0 R 21 0 R 22 0 R 23 0 R]") {
            obj(20, link("0 0 10 10", "/A << /S /URI /URI (https://example.com/a?b=1) >>"))
            obj(21, link("0 0 10 10", "/A << /S /GoToR /F (other.pdf) /D [3 /Fit] >>"))
            obj(22, link("0 0 10 10", "/A << /S /GoToR /F << /F (x.pdf) /UF (y.pdf) >> /D (chap1) >>"))
            obj(23, link("0 0 10 10", "/A << /S /JavaScript /JS (app.alert(1)) >>"))
        }
        val actions = d.links(0).map { it.action }
        assertEquals(3, actions.size) // JavaScript is never exposed
        assertEquals(PdfAction.Uri("https://example.com/a?b=1"), actions[0])
        assertEquals(PdfAction.GoToRemote("other.pdf", 3, null), actions[1])
        assertEquals(PdfAction.GoToRemote("y.pdf", null, "chap1"), actions[2])
    }

    @Test
    fun namedDestinations_fromDestsDictionaryAndNameTree() {
        val d = doc(
            catalogExtra = "/Dests 30 0 R /Names << /Dests 31 0 R >>",
            page0 = "/Annots [20 0 R 21 0 R 22 0 R 23 0 R]",
        ) {
            obj(30, "<< /old [4 0 R /Fit] /wrapped << /D [5 0 R /Fit] >> >>")
            obj(31, "<< /Kids [32 0 R 33 0 R] >>")
            obj(32, "<< /Limits [(a) (m)] /Names [(chapter.1) [4 0 R /XYZ 0 792 0] (b) [3 0 R /Fit]] >>")
            obj(33, "<< /Limits [(n) (z)] /Names [(section.9) [5 0 R /Fit]] >>")
            obj(20, link("0 0 10 10", "/Dest /old"))
            obj(21, link("0 0 10 10", "/A << /S /GoTo /D (chapter.1) >>"))
            obj(22, link("0 0 10 10", "/A << /S /GoTo /D (section.9) >>"))
            obj(23, link("0 0 10 10", "/Dest /wrapped"))
        }
        val pages = d.links(0).map { ((it.action as PdfAction.GoTo).destination).pageIndex }
        assertEquals(listOf(1, 1, 2, 2), pages)
    }

    @Test
    fun nameTree_withWrongLimits_isStillFound() {
        val d = doc(catalogExtra = "/Names << /Dests 31 0 R >>", page0 = "/Annots [20 0 R]") {
            obj(31, "<< /Kids [32 0 R] >>")
            obj(32, "<< /Limits [(x) (z)] /Names [(name) [4 0 R /Fit]] >>")
            obj(20, link("0 0 10 10", "/A << /S /GoTo /D (name) >>"))
        }
        assertEquals(1, ((d.links(0)[0].action as PdfAction.GoTo).destination).pageIndex)
    }

    @Test
    fun unknownNameOrPage_dropsTheLink() {
        val d = doc(page0 = "/Annots [20 0 R 21 0 R 22 0 R]") {
            obj(20, link("0 0 10 10", "/A << /S /GoTo /D (nope) >>"))
            obj(21, link("0 0 10 10", "/Dest [99 0 R /Fit]"))
            obj(22, link("0 0 10 10", "/A << /S /Named /N /NextPage >>"))
        }
        assertTrue(d.links(0).isEmpty())
    }

    @Test
    fun hiddenAndNonLinkAnnotations_areSkipped() {
        val d = doc(page0 = "/Annots [20 0 R 21 0 R 22 0 R]") {
            obj(20, link("0 0 10 10", "/F 2 /A << /S /URI /URI (a) >>"))
            obj(21, "<< /Type /Annot /Subtype /Text /Rect [0 0 10 10] /A << /S /URI /URI (b) >> >>")
            obj(22, link("0 0 10 10", "/F 4 /A << /S /URI /URI (c) >>"))
        }
        assertEquals(listOf(PdfAction.Uri("c")), d.links(0).map { it.action })
    }

    @Test
    fun rotatedPage_mapsRectAndPoint() {
        val t = TestPdf()
        t.pages("/MediaBox [0 0 200 100] /Rotate 90 /Annots [20 0 R]", "/MediaBox [0 0 200 100] /Rotate 90")
        t.obj(20, link("10 10 30 20", "/Dest [4 0 R /XYZ 10 90 0]"))
        val d = PdfDocument.open(t.build())
        // 90 clockwise: displayed size 100 x 200; (x', y') -> (H - y', x') with H = 100
        val l = d.links(0)[0]
        assertEquals(PdfRect(10.0, 10.0, 20.0, 30.0), l.bounds)
        val dest = (l.action as PdfAction.GoTo).destination
        assertEquals(PdfDestination(1, PdfDestinationKind.XYZ, 90.0, 10.0, null), dest)
    }

    @Test
    fun cropBox_shiftsTheOrigin() {
        val t = TestPdf()
        t.pages("/MediaBox [0 0 612 792] /CropBox [100 100 300 400] /Annots [20 0 R]")
        t.obj(20, link("120 380 150 390", "/A << /S /URI /URI (u) >>"))
        val d = PdfDocument.open(t.build())
        assertEquals(PdfRect(20.0, 10.0, 50.0, 20.0), d.links(0)[0].bounds)
    }

    @Test
    fun outline_hasTitlesChildrenAndOpenState() {
        val d = doc(catalogExtra = "/Outlines 40 0 R") {
            obj(40, "<< /Type /Outlines /First 41 0 R /Last 42 0 R /Count 3 >>")
            obj(41, "<< /Title (Intro) /Parent 40 0 R /Next 42 0 R /Dest [3 0 R /Fit] >>")
            obj(42, "<< /Title <FEFF00C100F1> /Parent 40 0 R /Prev 41 0 R /First 43 0 R /Count -1 /A << /S /GoTo /D [5 0 R /Fit] >> >>")
            obj(43, "<< /Title (Child) /Parent 42 0 R /A << /S /URI /URI (https://x.org) >> >>")
        }
        val o = d.outline()
        assertEquals(listOf("Intro", "Áñ"), o.map { it.title })
        assertEquals(PdfAction.GoTo(PdfDestination(0, PdfDestinationKind.FIT)), o[0].action)
        assertTrue(o[0].isOpen)
        assertFalse(o[1].isOpen)
        assertEquals(PdfAction.GoTo(PdfDestination(2, PdfDestinationKind.FIT)), o[1].action)
        assertEquals("Child", o[1].children.single().title)
        assertEquals(PdfAction.Uri("https://x.org"), o[1].children.single().action)
    }

    @Test
    fun outline_withCyclesTerminates() {
        val d = doc(catalogExtra = "/Outlines 40 0 R") {
            obj(40, "<< /Type /Outlines /First 41 0 R >>")
            obj(41, "<< /Title (A) /Next 42 0 R /First 41 0 R >>")
            obj(42, "<< /Title (B) /Next 41 0 R /First 40 0 R >>")
        }
        val o = d.outline()
        assertEquals(listOf("A", "B"), o.map { it.title })
    }

    @Test
    fun outline_missing_isEmpty() {
        assertTrue(doc().outline().isEmpty())
    }

    @Test
    fun outlineItemLimit_isHonoured() {
        val t = TestPdf()
        t.pages("")
        t.obj(1, "<< /Type /Catalog /Pages 2 0 R /Outlines 40 0 R >>")
        t.obj(40, "<< /First 100 0 R >>")
        for (i in 0 until 50) t.obj(100 + i, "<< /Title (t$i) ${if (i < 49) "/Next ${101 + i} 0 R" else ""} >>")
        val d = PdfDocument.open(t.build(), limits = PdfLimits(maxOutlineItems = 10))
        assertEquals(10, d.outline().size)
    }

    @Test
    fun linksIndexOutOfRange_throws() {
        try {
            doc().links(7)
            org.junit.Assert.fail()
        } catch (e: IndexOutOfBoundsException) {
            // expected
        }
    }
}
