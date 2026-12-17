package com.local.idpdf

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.Locale

/**
 * Tiny single-page PDF writer. Images are embedded as JPEG streams (DCTDecode), so the
 * pixels we hand over are stored as-is (no re-rendering) and the file stays small.
 * Pure Kotlin: no Android dependencies, so it can be unit tested on a PC.
 */
object PdfWriter {

    class JpegImage(val jpeg: ByteArray, val widthPx: Int, val heightPx: Int)

    /** Rectangle in PDF points, origin at the TOP-left of the page (converted internally). */
    class Placement(val image: JpegImage, val x: Double, val yTop: Double, val w: Double, val h: Double)

    const val A4_W = 595.276
    const val A4_H = 841.890

    fun write(out: OutputStream, placements: List<Placement>, pageW: Double = A4_W, pageH: Double = A4_H) {
        val buf = ByteArrayOutputStream()
        val offsets = mutableListOf<Int>()
        fun ascii(s: String) = buf.write(s.toByteArray(Charsets.ISO_8859_1))
        fun num(d: Double) = String.format(Locale.US, "%.3f", d)
        fun beginObj() { offsets += buf.size(); ascii("${offsets.size} 0 obj\n") }

        ascii("%PDF-1.4\n")
        buf.write(byteArrayOf('%'.code.toByte(), 0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), '\n'.code.toByte()))

        val n = placements.size
        val imgObj0 = 5 // objects: 1 catalog, 2 pages, 3 page, 4 content, 5.. images

        beginObj(); ascii("<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
        beginObj(); ascii("<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n")

        val xobjs = (0 until n).joinToString(" ") { "/Im$it ${imgObj0 + it} 0 R" }
        beginObj()
        ascii("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${num(pageW)} ${num(pageH)}] ")
        ascii("/Resources << /XObject << $xobjs >> /ProcSet [/PDF /ImageC] >> /Contents 4 0 R >>\nendobj\n")

        val content = StringBuilder()
        placements.forEachIndexed { i, p ->
            val yBottom = pageH - p.yTop - p.h
            content.append("q ${num(p.w)} 0 0 ${num(p.h)} ${num(p.x)} ${num(yBottom)} cm /Im$i Do Q\n")
        }
        val cBytes = content.toString().toByteArray(Charsets.ISO_8859_1)
        beginObj(); ascii("<< /Length ${cBytes.size} >>\nstream\n"); buf.write(cBytes); ascii("\nendstream\nendobj\n")

        placements.forEach { p ->
            val im = p.image
            beginObj()
            ascii("<< /Type /XObject /Subtype /Image /Width ${im.widthPx} /Height ${im.heightPx} ")
            ascii("/ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${im.jpeg.size} >>\nstream\n")
            buf.write(im.jpeg)
            ascii("\nendstream\nendobj\n")
        }

        val xref = buf.size()
        ascii("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { ascii(String.format(Locale.US, "%010d 00000 n \n", it)) }
        ascii("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        buf.writeTo(out)
    }
}
