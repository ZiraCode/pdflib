package io.github.ziracode.pdflib.view

import io.github.ziracode.pdflib.PdfAction
import io.github.ziracode.pdflib.PdfDestination
import io.github.ziracode.pdflib.PdfDocument
import io.github.ziracode.pdflib.PdfPageText
import io.github.ziracode.pdflib.PdfRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ViewerTest {
    private fun page(file: String) = PdfDocument.open(File("../corpus/$file-links.pdf")).use { it.text(1) }

    private fun PdfPageText.box(word: String, offset: Int = 0): PdfRect {
        val line = lines.first { it.text.contains(word) }
        val start = line.text.indexOf(word) + offset
        return line.rect(start, start + 1)!!
    }

    private val PdfRect.x get() = left + width / 2
    private val PdfRect.y get() = top + height / 2

    @Test fun selectsOriginalAccentedWord() {
        val page = page("libreoffice")
        val box = page.box("pingüino", 4)
        val selection = TextSelection.at(page, box.x, box.y)!!
        assertEquals("pingüino", selection.text())
        assertEquals(1, selection.rectangles().size)
    }

    @Test fun extendsInBothDirectionsAndShrinksBackToTheWord() {
        val page = page("libreoffice")
        val middle = page.box("especialidad", 3)
        val selection = TextSelection.at(page, middle.x, middle.y)!!
        val first = page.box("café de especialidad")
        selection.extend(first.x, first.y)
        assertEquals("café de especialidad", selection.text())
        val last = page.box("pan del", 2)
        selection.extend(last.x, last.y)
        assertEquals("especialidad, de pan", selection.text())
        selection.extend(middle.x, middle.y)
        assertEquals("especialidad", selection.text())
    }

    @Test fun wrappedTextRetainsItsTwoBoxesAndLineBreak() {
        val page = page("latex")
        val start = page.box("apartado", 2)
        val end = page.box("intermedio", 9)
        val selection = TextSelection.at(page, start.x, start.y)!!
        selection.extend(end.x, end.y)
        assertEquals("apartado\nintermedio", selection.text())
        assertEquals(2, selection.rectangles().size)
    }

    @Test fun ignoresBlankMargins() {
        assertNull(TextSelection.at(page("latex"), 2.0, 2.0))
    }

    @Test fun adjustsEitherHandleWithoutKeepingTheOriginalWordSelected() {
        val page = page("libreoffice")
        val word = page.box("especialidad")
        val selection = TextSelection.at(page, word.x, word.y)!!
        fun drag(handle: TextSelection.Handle, offset: Int) {
            val box = page.box("especialidad", offset)
            selection.move(handle, box.x, box.y)
        }
        drag(TextSelection.Handle.START, 4)
        assertEquals("cialidad", selection.text())
        drag(TextSelection.Handle.END, 7)
        assertEquals("cial", selection.text())
        drag(TextSelection.Handle.START, 0)
        assertEquals("especial", selection.text())
        drag(TextSelection.Handle.END, 11)
        assertEquals("especialidad", selection.text())
        assertEquals(word, selection.endpoint(TextSelection.Handle.START))
    }

    @Test fun handlesCanSpanLinesAndCannotCross() {
        val page = page("latex")
        val first = page.box("apartado", 0)
        val last = page.box("intermedio", 9)
        val selection = TextSelection.at(page, first.x, first.y)!!
        selection.move(TextSelection.Handle.END, last.x, last.y)
        assertEquals("apartado\nintermedio", selection.text())
        selection.move(TextSelection.Handle.START, last.x, last.y)
        selection.move(TextSelection.Handle.END, first.x, first.y)
        assertEquals("o", selection.text())
        assertEquals(last, selection.endpoint(TextSelection.Handle.END))
    }

    @Test fun distinctLinksToTheSamePageKeepTheirSectionCoordinates() {
        PdfDocument.open(File("../corpus/libreoffice-links.pdf")).use { doc ->
            val targets = doc.links(0).mapNotNull { (it.action as? PdfAction.GoTo)?.destination }
                .filter { it.pageIndex == 1 }.map { PageTarget.resolve(it, 595 to 842, null) }.sortedBy { it.y }
            assertEquals(2, targets.size)
            assertEquals(56.7, targets.first().x, 0.1)
            assertEquals(68.05, targets.first().y, 0.1)
            assertEquals(165.55, targets.last().y, 0.1)
        }
    }

    @Test fun missingOrInvalidCoordinatesStartAtTheTextOrAtThePageEdge() {
        val page = page("latex")
        val size = 595 to 842
        val first = page.lines.first().bounds
        val link = PdfDestination(1)
        assertEquals(PageTarget(first.left, first.top), PageTarget.resolve(link, size, page))
        assertEquals(PageTarget(0.0, 0.0), PageTarget.resolve(link, size, null))
        assertEquals(PageTarget(first.left, first.top),
            PageTarget.resolve(link.copy(x = Double.NaN, y = -1.0), size, page))
        val second = page.lines[1].bounds
        assertEquals(PageTarget(second.left, second.top),
            PageTarget.resolve(link.copy(y = second.top), size, page))
    }

    @Test fun pageHeightTracksZoomEvenWhenBitmapIsCapped() {
        val width = (1080 * ZoomContainer.MAX_ZOOM).toInt()
        val dimensions = PageGeometry(width, 500 to 750)
        assertEquals(8100, dimensions.height)
        assertTrue(dimensions.bitmapWidth < width)
        assertTrue(dimensions.bitmapWidth.toLong() * dimensions.bitmapHeight <= 6_000_000L)
        assertEquals(1.5, dimensions.bitmapHeight.toDouble() / dimensions.bitmapWidth, 0.002)
    }

    @Test fun boundsExtremeAspectRatios() {
        for (size in listOf(1 to Int.MAX_VALUE, Int.MAX_VALUE to 1, 595 to 842, 1 to 1)) {
            for (width in listOf(1, 1080, 4320, Int.MAX_VALUE)) {
                val p = PageGeometry(width, size)
                assertTrue(p.height in 1..0xffffff)
                assertTrue(p.bitmapWidth in 1..4096 && p.bitmapHeight in 1..4096)
                assertTrue(p.bitmapWidth.toLong() * p.bitmapHeight <= 6_000_000L)
            }
        }
    }
}
