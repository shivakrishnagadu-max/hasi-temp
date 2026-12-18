package com.local.idpdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class PdfWriterTest {

    /** Read width/height from a JPEG's SOF marker. */
    private fun jpeg(bytes: ByteArray): PdfWriter.JpegImage {
        var i = 2
        while (i < bytes.size - 9) {
            if (bytes[i] != 0xFF.toByte()) { i++; continue }
            val marker = bytes[i + 1].toInt() and 0xFF
            val len = ((bytes[i + 2].toInt() and 0xFF) shl 8) or (bytes[i + 3].toInt() and 0xFF)
            if (marker in 0xC0..0xC3) {
                val h = ((bytes[i + 5].toInt() and 0xFF) shl 8) or (bytes[i + 6].toInt() and 0xFF)
                val w = ((bytes[i + 7].toInt() and 0xFF) shl 8) or (bytes[i + 8].toInt() and 0xFF)
                return PdfWriter.JpegImage(bytes, w, h)
            }
            i += 2 + len
        }
        error("no SOF marker")
    }

    @Test
    fun layoutIsCentredAndStacked() {
        val r = PageLayout.compute(100.0, 1.6, true, true, 3.0)
        val f = r.front!!; val bk = r.back!!; val s = r.sign!!
        assertEquals(PdfWriter.A4_W, f.x * 2 + f.w, 0.01)
        assertEquals(f.w, bk.w, 1e-9); assertEquals(f.h, bk.h, 1e-9)
        assertTrue(bk.y > f.y + f.h)
        assertTrue(s.y > bk.y + bk.h)
        assertTrue(s.y + s.h < PdfWriter.A4_H)
        // largest size still fits on the page
        val big = PageLayout.compute(120.0, 1.45, true, true, 1.5)
        assertTrue(big.sign!!.y + big.sign!!.h < PdfWriter.A4_H)
    }

    @Test
    fun fullAadhaarLayoutFitsWithSignature() {
        // Tall e-Aadhaar page and wide "both sides" strip: both fit above the signature on A4.
        for (aspect in listOf(0.7, 3.2)) {
            val r = PageLayout.compute(100.0, null, true, true, 3.0, fullAspect = aspect)
            assertTrue(r.front == null && r.back == null)
            val f = r.full!!; val s = r.sign!!
            assertEquals(PdfWriter.A4_W, f.x * 2 + f.w, 0.01)
            assertEquals(aspect, f.w / f.h, 1e-6)
            assertTrue(s.y >= f.y + f.h)
            assertTrue(s.y + s.h <= PdfWriter.A4_H - 15 * PageLayout.MM + 0.01)
        }
    }

    @Test
    fun writesValidXref() {
        val fake = PdfWriter.JpegImage(ByteArray(100) { 1 }, 20, 10)
        val p = PdfWriter.Placement(fake, 10.0, 10.0, 100.0, 60.0)
        val bos = ByteArrayOutputStream()
        PdfWriter.write(bos, listOf(p, p))
        val s = String(bos.toByteArray(), Charsets.ISO_8859_1)
        assertTrue(s.startsWith("%PDF-1.4"))
        assertTrue(s.trimEnd().endsWith("%%EOF"))
        val xref = s.substringAfterLast("startxref\n").trim().lines().first().toInt()
        val entries = s.substring(xref).lines().drop(3).takeWhile { it.endsWith(" n ") }
        assertEquals(6, entries.size)
        entries.forEachIndexed { i, e ->
            val off = e.substring(0, 10).toInt()
            assertTrue("obj ${i + 1}", s.startsWith("${i + 1} 0 obj", off))
        }
    }

    /** Builds a PDF from real sample JPEGs when -DsampleDir=... is given (front.jpg, back.jpg, sign.jpg). */
    @Test
    fun samplePdf() {
        val dir = System.getProperty("sampleDir").orEmpty()
        if (dir.isEmpty() || !File(dir, "front.jpg").exists()) return
        val front = jpeg(File(dir, "front.jpg").readBytes())
        val back = jpeg(File(dir, "back.jpg").readBytes())
        val sign = jpeg(File(dir, "sign.jpg").readBytes())
        val r = PageLayout.compute(100.0, front.widthPx.toDouble() / front.heightPx, true, true, sign.widthPx.toDouble() / sign.heightPx)
        fun place(im: PdfWriter.JpegImage, b: PageLayout.Box) = PdfWriter.Placement(im, b.x, b.y, b.w, b.h)
        val list = listOf(place(front, r.front!!), place(back, r.back!!), place(sign, r.sign!!))
        File(dir, "sample.pdf").outputStream().use { PdfWriter.write(it, list) }
    }
}
