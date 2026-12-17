package com.local.idpdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.PointF
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

object ImageTools {

    /** Decode an image from the gallery/camera, honouring EXIF rotation, longest side <= maxSide. */
    fun load(ctx: Context, uri: Uri, maxSide: Int = 3200): Bitmap {
        val cr = ctx.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) error("This file is not a readable image")
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bmp = cr.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, opts) }
            ?: error("Could not decode image")

        val orientation = try {
            cr.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) { ExifInterface.ORIENTATION_NORMAL }

        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
        }
        val longest = max(bmp.width, bmp.height)
        if (longest > maxSide) {
            val s = maxSide.toFloat() / longest
            m.postScale(s, s)
        }
        if (!m.isIdentity) {
            val r = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (r != bmp) bmp.recycle()
            bmp = r
        }
        return ensureArgb(bmp)
    }

    fun ensureArgb(b: Bitmap): Bitmap =
        if (b.config == Bitmap.Config.ARGB_8888) b else b.copy(Bitmap.Config.ARGB_8888, false)

    /** Rotate clockwise by 0/90/180/270. */
    fun rotate(b: Bitmap, degCw: Int): Bitmap {
        val d = ((degCw % 360) + 360) % 360
        if (d == 0) return b
        val m = Matrix().apply { postRotate(d.toFloat()) }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }

    /** Map points of an image of size (w,h) after rotating the image clockwise by degCw. */
    fun rotatePoints(pts: Array<PointF>, w: Int, h: Int, degCw: Int): Array<PointF> {
        val d = ((degCw % 360) + 360) % 360
        return Array(pts.size) { i ->
            val p = pts[i]
            when (d) {
                90 -> PointF(h - p.y, p.x)
                180 -> PointF(w - p.x, h - p.y)
                270 -> PointF(p.y, w - p.x)
                else -> PointF(p.x, p.y)
            }
        }
    }

    fun scaleToMax(b: Bitmap, maxSide: Int): Bitmap {
        val longest = max(b.width, b.height)
        if (longest <= maxSide) return b
        val s = maxSide.toFloat() / longest
        return Bitmap.createScaledBitmap(b, (b.width * s).roundToInt().coerceAtLeast(1), (b.height * s).roundToInt().coerceAtLeast(1), true)
    }

    fun saveJpeg(b: Bitmap, f: File, q: Int = 97) {
        FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.JPEG, q, it) }
    }

    fun savePng(b: Bitmap, f: File) {
        FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    fun loadFile(f: File): Bitmap =
        ensureArgb(BitmapFactory.decodeFile(f.absolutePath) ?: error("Missing image ${f.name}"))

    /** Order 4 points as top-left, top-right, bottom-right, bottom-left. */
    fun order(pts: Array<PointF>): Array<PointF> {
        val tl = pts.minBy { it.x + it.y }
        val br = pts.maxBy { it.x + it.y }
        val tr = pts.minBy { it.y - it.x }
        val bl = pts.maxBy { it.y - it.x }
        val res = arrayOf(tl, tr, br, bl)
        if (res.toSet().size < 4) {
            // Degenerate case: sort by angle around the centroid instead.
            val cx = pts.sumOf { it.x.toDouble() } / 4
            val cy = pts.sumOf { it.y.toDouble() } / 4
            val s = pts.sortedBy { kotlin.math.atan2(it.y - cy, it.x - cx) }
            val start = s.indices.minBy { s[it].x + s[it].y }
            return Array(4) { PointF(s[(start + it) % 4].x, s[(start + it) % 4].y) }
        }
        return Array(4) { PointF(res[it].x, res[it].y) }
    }

    fun insetRect(w: Int, h: Int, frac: Float): Array<PointF> {
        val dx = w * frac; val dy = h * frac
        return arrayOf(PointF(dx, dy), PointF(w - dx, dy), PointF(w - dx, h - dy), PointF(dx, h - dy))
    }
}
