package io.github.ziracode.pdflib

import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.Random

/**
 * Mutation fuzzing: damaged copies of valid PDFs must either open or fail with
 * [PdfException]; anything else (or a slow case) fails the test.
 */
class FuzzTest {

    private fun seeds(): List<Pair<String, ByteArray>> {
        val out = ArrayList<Pair<String, ByteArray>>()
        out.add("classic" to TestPdf.simple(4))
        out.add("xrefstream" to TestPdf().pages("/MediaBox [0 0 5 6]", "/Rotate 90").buildXrefStream(useObjStm = false))
        out.add("objstm" to TestPdf().pages("/MediaBox [0 0 5 6]", "/Rotate 90", "").buildXrefStream(useObjStm = true))
        val base = TestPdf().pages("/MediaBox [0 0 10 10]").obj(10, "<< /Title (Old) >>").build("/Root 1 0 R /Info 10 0 R")
        out.add("incremental" to TestPdf.incrementalUpdate(base, mapOf(10 to "<< /Title (New) >>"), 11, "/Root 1 0 R /Info 10 0 R"))
        out.add("navigation" to navigationSeed(useObjStm = false))
        out.add("navigation-objstm" to navigationSeed(useObjStm = true))
        File("../corpus").listFiles { f -> f.extension.equals("pdf", true) }?.sortedBy { it.name }?.forEach {
            out.add(it.name to it.readBytes())
        }
        return out
    }

    private fun navigationSeed(useObjStm: Boolean): ByteArray {
        val t = TestPdf()
        t.pages(
            "/MediaBox [0 0 612 792] /Rotate 90 /Annots [20 0 R 21 0 R 22 0 R]",
            "/MediaBox [0 0 612 792] /CropBox [10 10 300 400]",
        )
        t.obj(1, "<< /Type /Catalog /Pages 2 0 R /Outlines 40 0 R /Dests 30 0 R /Names << /Dests 31 0 R >> >>")
        t.obj(20, "<< /Subtype /Link /Rect [100 600 200 620] /A << /S /GoTo /D [4 0 R /XYZ 72 700 0] >> >>")
        t.obj(21, "<< /Subtype /Link /Rect [0 0 50 50] /A << /S /URI /URI (https://example.com) >> >>")
        t.obj(22, "<< /Subtype /Link /Rect [0 0 50 50] /Dest (name.1) >>")
        t.obj(30, "<< /old [4 0 R /Fit] >>")
        t.obj(31, "<< /Kids [32 0 R] >>")
        t.obj(32, "<< /Limits [(a) (z)] /Names [(name.1) [3 0 R /FitH 100]] >>")
        t.obj(40, "<< /First 41 0 R /Count 2 >>")
        t.obj(41, "<< /Title (One) /Next 42 0 R /Dest /old >>")
        t.obj(42, "<< /Title (Two) /Parent 40 0 R /First 43 0 R /A << /S /GoToR /F (x.pdf) /D [1 /Fit] >> >>")
        t.obj(43, "<< /Title (Sub) /Parent 42 0 R /Dest [3 0 R /Fit] >>")
        return if (useObjStm) t.buildXrefStream(useObjStm = true) else t.build()
    }

    private fun exercise(bytes: ByteArray) {
        val limits = PdfLimits(maxStreamBytes = 4 * 1024 * 1024, maxTotalInflatedBytes = 16L * 1024 * 1024)
        try {
            // The password opens the encrypted corpus sample; other files ignore it.
            PdfDocument.open(bytes, "usuario", limits).use { doc ->
                val n = minOf(doc.pageCount, 50)
                for (i in 0 until n) {
                    try {
                        doc.page(i)
                        doc.links(i)
                        doc.searchPage(i, "page")
                    } catch (e: PdfException) {
                    }
                }
                try {
                    doc.outline()
                } catch (e: PdfException) {
                }
                doc.metadata
            }
        } catch (e: PdfException) {
            // expected for damaged input
        }
    }

    private fun mutate(src: ByteArray, r: Random): ByteArray {
        var b = src.copyOf()
        val ops = 1 + r.nextInt(4)
        repeat(ops) {
            when (r.nextInt(6)) {
                0 -> if (b.isNotEmpty()) b[r.nextInt(b.size)] = r.nextInt(256).toByte()
                1 -> b = b.copyOf(r.nextInt(b.size + 1)) // truncate
                2 -> if (b.size > 2) { // delete a chunk
                    val from = r.nextInt(b.size - 1)
                    val len = 1 + r.nextInt(minOf(64, b.size - from))
                    b = b.copyOfRange(0, from) + b.copyOfRange(from + len, b.size)
                }
                3 -> if (b.isNotEmpty()) { // duplicate a chunk
                    val from = r.nextInt(b.size)
                    val len = 1 + r.nextInt(minOf(64, b.size - from))
                    val at = r.nextInt(b.size)
                    b = b.copyOfRange(0, at) + b.copyOfRange(from, from + len) + b.copyOfRange(at, b.size)
                }
                4 -> if (b.isNotEmpty()) { // flip digits to huge numbers
                    val s = String(b, Charsets.ISO_8859_1)
                    val digit = Regex("\\d+").findAll(s).toList()
                    if (digit.isNotEmpty()) {
                        val m = digit[r.nextInt(digit.size)]
                        b = (s.substring(0, m.range.first) + "99999999999" + s.substring(m.range.last + 1)).toByteArray(Charsets.ISO_8859_1)
                    }
                }
                else -> if (b.isNotEmpty()) { // swap two bytes
                    val i = r.nextInt(b.size)
                    val j = r.nextInt(b.size)
                    val t = b[i]
                    b[i] = b[j]
                    b[j] = t
                }
            }
        }
        return b
    }

    @Test(timeout = 180_000)
    fun mutatedPdfsNeverCrashOrHang() {
        val seeds = seeds()
        var cases = 0
        for ((name, bytes) in seeds) {
            val r = Random(name.hashCode().toLong())
            exercise(bytes) // the pristine seed must work
            repeat(1200) { i ->
                val m = mutate(bytes, r)
                val t0 = System.nanoTime()
                try {
                    exercise(m)
                } catch (t: Throwable) {
                    val f = File("build/fuzz-failure-$name-$i.pdf")
                    f.writeBytes(m)
                    throw AssertionError("fuzz failure in seed $name case $i (saved ${f.path}): $t", t)
                }
                val ms = (System.nanoTime() - t0) / 1_000_000
                if (ms > 3000) fail("seed $name case $i took ${ms}ms")
                cases++
            }
        }
        println("fuzz cases: $cases")
    }

    @Test
    fun pristineSeedsOpen() {
        for ((name, bytes) in seeds()) {
            try {
                PdfDocument.open(bytes, "usuario").use { it.pageCount }
            } catch (e: PdfException) {
                fail("seed $name: $e")
            }
        }
    }
}
