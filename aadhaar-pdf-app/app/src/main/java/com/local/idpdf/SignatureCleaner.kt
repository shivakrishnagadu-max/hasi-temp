package com.local.idpdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.graphics.RectF
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Makes the paper behind a stamp/signature pure white while keeping ink and printed text.
 *  - estimate the (uneven, shadowed) paper colour with a dilate + blur
 *  - divide the photo by it -> flat white paper
 *  - pixels close to white become exactly white; darker pixels keep their (normalised) colour
 */
object SignatureCleaner {
    private const val WHITE = 232f   // >= this (darkest channel) -> pure white
    private const val KEEP = 190f    // <= this -> kept unchanged; linear blend in between

    class Result(val normalized: FloatArray, val darkest: FloatArray, val w: Int, val h: Int)

    private fun normalize(src: Bitmap): Result {
        val w = src.width; val h = src.height
        val rgba = Mat(); Utils.bitmapToMat(src, rgba)
        val rgb = Mat(); Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
        val bg = Mat()
        Imgproc.dilate(rgb, bg, Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(15.0, 15.0)))
        var k = max(31, max(w, h) / 12)
        if (k % 2 == 0) k++
        Imgproc.GaussianBlur(bg, bg, Size(k.toDouble(), k.toDouble()), 0.0)
        val f = Mat(); val bgf = Mat()
        rgb.convertTo(f, CvType.CV_32FC3)
        bg.convertTo(bgf, CvType.CV_32FC3)
        Core.max(bgf, Scalar(1.0, 1.0, 1.0), bgf)
        val norm = Mat()
        Core.divide(f, bgf, norm, 255.0)
        val data = FloatArray(w * h * 3)
        norm.get(0, 0, data)
        val darkest = FloatArray(w * h)
        for (i in 0 until w * h) {
            val r = data[i * 3].coerceAtMost(255f)
            val g = data[i * 3 + 1].coerceAtMost(255f)
            val b = data[i * 3 + 2].coerceAtMost(255f)
            data[i * 3] = r; data[i * 3 + 1] = g; data[i * 3 + 2] = b
            darkest[i] = minOf(r, minOf(g, b))
        }
        listOf(rgba, rgb, bg, f, bgf, norm).forEach { it.release() }
        return Result(data, darkest, w, h)
    }

    /** Bounding box of ink/text (ignoring specks), in bitmap coordinates, or null if nothing found. */
    private fun contentBox(r: Result): RectF? {
        val w = r.w; val h = r.h
        val mb = ByteArray(w * h)
        for (i in 0 until w * h) if (r.darkest[i] < KEEP + 15) mb[i] = 1
        val m = Mat(h, w, CvType.CV_8U); m.put(0, 0, mb)
        Imgproc.morphologyEx(m, m, Imgproc.MORPH_OPEN, Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(2.0, 2.0)))
        val labels = Mat(); val stats = Mat(); val cents = Mat()
        val n = Imgproc.connectedComponentsWithStats(m, labels, stats, cents)
        val minArea = max(6, (w * h) / 200_000)
        var x0 = Int.MAX_VALUE; var y0 = Int.MAX_VALUE; var x1 = -1; var y1 = -1
        for (i in 1 until n) {
            val area = stats.get(i, Imgproc.CC_STAT_AREA)[0].toInt()
            if (area < minArea) continue
            val l = stats.get(i, Imgproc.CC_STAT_LEFT)[0].toInt()
            val t = stats.get(i, Imgproc.CC_STAT_TOP)[0].toInt()
            val cw = stats.get(i, Imgproc.CC_STAT_WIDTH)[0].toInt()
            val ch = stats.get(i, Imgproc.CC_STAT_HEIGHT)[0].toInt()
            // ignore blobs that hug the image border (table edges, shadows)
            if (cw > w * 0.9 && ch > h * 0.9) continue
            x0 = minOf(x0, l); y0 = minOf(y0, t); x1 = max(x1, l + cw); y1 = max(y1, t + ch)
        }
        listOf(m, labels, stats, cents).forEach { it.release() }
        if (x1 < 0) return null
        return RectF(x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat())
    }

    /** Initial crop suggestion (corners) for a raw signature photo. */
    fun suggestCrop(src: Bitmap): Array<PointF> {
        val small = ImageTools.scaleToMax(src, 1000)
        val s = src.width.toFloat() / small.width
        val box = try { contentBox(normalize(small)) } catch (_: Throwable) { null }
        if (small != src) small.recycle()
        if (box == null) return ImageTools.insetRect(src.width, src.height, 0.02f)
        val pad = 0.04f * max(box.width(), box.height())
        val l = ((box.left - pad) * s).coerceAtLeast(0f)
        val t = ((box.top - pad) * s).coerceAtLeast(0f)
        val r = ((box.right + pad) * s).coerceAtMost(src.width.toFloat())
        val b = ((box.bottom + pad) * s).coerceAtMost(src.height.toFloat())
        return arrayOf(PointF(l, t), PointF(r, t), PointF(r, b), PointF(l, b))
    }

    /** Clean background to pure white and trim to the content. */
    fun clean(srcIn: Bitmap): Bitmap {
        val src = ImageTools.scaleToMax(srcIn, 2000)
        val r = normalize(src)
        val w = r.w; val h = r.h
        val px = IntArray(w * h)
        val span = WHITE - KEEP
        for (i in 0 until w * h) {
            val a = ((WHITE - r.darkest[i]) / span).coerceIn(0f, 1f)
            val inv = (1 - a) * 255f
            val cr = (r.normalized[i * 3] * a + inv).roundToInt().coerceIn(0, 255)
            val cg = (r.normalized[i * 3 + 1] * a + inv).roundToInt().coerceIn(0, 255)
            val cb = (r.normalized[i * 3 + 2] * a + inv).roundToInt().coerceIn(0, 255)
            px[i] = Color.rgb(cr, cg, cb)
        }
        val out = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        val box = contentBox(r) ?: return out
        val pad = (0.03f * max(box.width(), box.height())).roundToInt().coerceAtLeast(6)
        val l = (box.left.roundToInt() - pad).coerceAtLeast(0)
        val t = (box.top.roundToInt() - pad).coerceAtLeast(0)
        val rr = (box.right.roundToInt() + pad).coerceAtMost(w)
        val b = (box.bottom.roundToInt() + pad).coerceAtMost(h)
        if (rr - l < 8 || b - t < 8) return out
        val cropped = Bitmap.createBitmap(out, l, t, rr - l, b - t)
        if (cropped != out) out.recycle()
        return cropped
    }
}
