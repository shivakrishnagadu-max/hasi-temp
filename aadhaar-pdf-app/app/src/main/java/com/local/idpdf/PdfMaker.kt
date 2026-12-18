package com.local.idpdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

/** Builds the A4 PDF (and a preview picture of it) from the three processed images. */
object PdfMaker {
    private const val DPI = 300.0
    private const val JPEG_Q = 92

    class Output(val pdf: File, val preview: Bitmap)

    fun make(ctx: Context, cardWidthMm: Double, fileName: String): Output {
        fun load(s: Slot) = Store.result(ctx, s).takeIf { it.exists() }?.let { ImageTools.loadFile(it) }
        // A single full-Aadhaar picture replaces the separate front and back.
        val full = load(Slot.FULL)
        val front = if (full == null) load(Slot.FRONT) else null
        val back = if (full == null) load(Slot.BACK) else null
        val sign = load(Slot.SIGN)
        require(full != null || front != null || back != null || sign != null) { "Add at least one picture first" }

        val cardAspect = (front ?: back)?.let { it.width.toDouble() / it.height }
        val layout = PageLayout.compute(
            cardWidthMm = cardWidthMm,
            frontAspect = cardAspect,
            hasFront = front != null,
            hasBack = back != null,
            signAspect = sign?.let { it.width.toDouble() / it.height },
            fullAspect = full?.let { it.width.toDouble() / it.height },
        )

        val placements = ArrayList<PdfWriter.Placement>()
        val previewItems = ArrayList<Pair<Bitmap, PageLayout.Box>>()
        fun add(b: Bitmap?, box: PageLayout.Box?) {
            if (b == null || box == null) return
            // Resample to 300 dpi at the printed size (never upscale) and store as JPEG.
            val targetW = (box.w / 72.0 * DPI).roundToInt()
            val targetH = (box.h / 72.0 * DPI).roundToInt()
            val img = if (b.width > targetW * 1.05) Bitmap.createScaledBitmap(b, targetW, targetH, true) else b
            val bos = ByteArrayOutputStream()
            flattenOnWhite(img).compress(Bitmap.CompressFormat.JPEG, JPEG_Q, bos)
            placements += PdfWriter.Placement(PdfWriter.JpegImage(bos.toByteArray(), img.width, img.height), box.x, box.y, box.w, box.h)
            previewItems += img to box
        }
        add(full, layout.full)
        add(front, layout.front)
        add(back, layout.back)
        add(sign, layout.sign)

        val safe = fileName.trim().ifEmpty { "Aadhaar" }.replace(Regex("[^A-Za-z0-9._ -]"), "_").removeSuffix(".pdf")
        val out = File(Store.outDir(ctx), "$safe.pdf")
        Store.outDir(ctx).listFiles()?.forEach { if (it != out) it.delete() }
        FileOutputStream(out).use { PdfWriter.write(it, placements) }

        // Preview at ~100 dpi
        val k = 1000.0 / PdfWriter.A4_W
        val pv = Bitmap.createBitmap(1000, (PdfWriter.A4_H * k).roundToInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(pv)
        c.drawColor(Color.WHITE)
        val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        for ((img, box) in previewItems) {
            c.drawBitmap(img, null, RectF((box.x * k).toFloat(), (box.y * k).toFloat(), ((box.x + box.w) * k).toFloat(), ((box.y + box.h) * k).toFloat()), p)
        }
        return Output(out, pv)
    }

    private fun flattenOnWhite(b: Bitmap): Bitmap {
        if (!b.hasAlpha()) return b
        val o = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        Canvas(o).apply { drawColor(Color.WHITE); drawBitmap(b, 0f, 0f, null) }
        return o
    }
}
