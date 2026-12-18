package com.local.idpdf

import android.graphics.Bitmap
import android.graphics.PointF
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfInt
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Finds the four corners of an ID card in a photo.
 *  1. Straight-line search: strong horizontal/vertical edges (low threshold, but only edge pixels whose
 *     gradient direction matches the line) -> best 2+2 line combination by area x edge support x card aspect.
 *  2. Fallback: GrabCut foreground segmentation -> convex hull -> quad.
 *  3. Fallback: a slightly inset full-image rectangle.
 */
object CardDetector {
    private const val WORK = 640.0
    private const val CARD_ASPECT = 1.585

    /**
     * @param card true for an ID card (prefers the 1.585 card shape); false for a document of any
     *   shape (e-Aadhaar letter, both sides on one page) - then only a large outline is accepted and
     *   otherwise the whole picture is kept, so nothing is cut off a flat screenshot.
     */
    fun detect(src: Bitmap, card: Boolean = true): Array<PointF> {
        val s = WORK / max(src.width, src.height)
        val sw = (src.width * s).roundToInt().coerceAtLeast(8)
        val sh = (src.height * s).roundToInt().coerceAtLeast(8)
        val small = Bitmap.createScaledBitmap(src, sw, sh, true)
        val rgba = Mat()
        Utils.bitmapToMat(small, rgba)
        if (small != src) small.recycle()
        val minFrac = if (card) 0.12 else 0.45
        val q = try { houghQuad(rgba, card) } catch (_: Throwable) { null }
            ?.takeIf { polyArea(it) >= minFrac * sw * sh }
            ?: try { grabCutQuad(rgba) } catch (_: Throwable) { null }
                ?.takeIf { polyArea(it) >= minFrac * sw * sh }
        rgba.release()
        val pts = q ?: return ImageTools.insetRect(src.width, src.height, if (card) 0.03f else 0f)
        val inv = 1.0 / s
        return ImageTools.order(Array(4) {
            PointF(
                (pts[it].x * inv).toFloat().coerceIn(0f, src.width.toFloat()),
                (pts[it].y * inv).toFloat().coerceIn(0f, src.height.toFloat())
            )
        })
    }

    // ---------------------------------------------------------------- line based

    private class Line(val rho: Double, val theta: Double)

    private fun intersect(a: Line, b: Line): Point? {
        val a1 = cos(a.theta); val b1 = sin(a.theta)
        val a2 = cos(b.theta); val b2 = sin(b.theta)
        val det = a1 * b2 - a2 * b1
        if (abs(det) < 1e-6) return null
        return Point((a.rho * b2 - b.rho * b1) / det, (a1 * b.rho - a2 * a.rho) / det)
    }

    private fun nms(lines: List<Line>, rTol: Double, tTol: Double, maxN: Int): List<Line> {
        val out = ArrayList<Line>()
        for (l in lines) {
            if (out.all { abs(l.rho - it.rho) > rTol || abs(l.theta - it.theta) > tTol }) out += l
            if (out.size >= maxN) break
        }
        return out
    }

    private fun support(map: ByteArray, w: Int, h: Int, a: Point, b: Point, n: Int = 50): Double {
        var hit = 0
        for (i in 0 until n) {
            val t = 0.12 + 0.76 * i / (n - 1)
            val x = (a.x + (b.x - a.x) * t).roundToInt()
            val y = (a.y + (b.y - a.y) * t).roundToInt()
            if (x in 0 until w && y in 0 until h && map[y * w + x] != 0.toByte()) hit++
        }
        return hit.toDouble() / n
    }

    private fun houghQuad(rgba: Mat, card: Boolean = true): Array<Point>? {
        val w = rgba.cols(); val h = rgba.rows()
        val gray = Mat()
        Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
        Imgproc.GaussianBlur(gray, gray, Size(5.0, 5.0), 0.0)
        val gx = Mat(); val gy = Mat(); val edges = Mat()
        Imgproc.Sobel(gray, gx, CvType.CV_32F, 1, 0)
        Imgproc.Sobel(gray, gy, CvType.CV_32F, 0, 1)
        Imgproc.Canny(gray, edges, 12.0, 36.0)

        val n = w * h
        val e = ByteArray(n); edges.get(0, 0, e)
        val fx = FloatArray(n); gx.get(0, 0, fx)
        val fy = FloatArray(n); gy.get(0, 0, fy)
        val eh = ByteArray(n); val ev = ByteArray(n)
        for (i in 0 until n) {
            if (e[i] == 0.toByte()) continue
            val m = sqrt(fx[i] * fx[i] + fy[i] * fy[i]) + 1e-6f
            if (abs(fy[i]) / m > 0.87f) eh[i] = -1
            if (abs(fx[i]) / m > 0.87f) ev[i] = -1
        }
        val ehM = Mat(h, w, CvType.CV_8U); ehM.put(0, 0, eh)
        val evM = Mat(h, w, CvType.CV_8U); evM.put(0, 0, ev)
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(5.0, 5.0))
        val ehD = Mat(); val evD = Mat()
        Imgproc.dilate(ehM, ehD, kernel); Imgproc.dilate(evM, evD, kernel)
        val ehd = ByteArray(n); ehD.get(0, 0, ehd)
        val evd = ByteArray(n); evD.get(0, 0, evd)

        val thr = (0.15 * minOf(w, h)).toInt()
        val lh = Mat(); val lv = Mat()
        Imgproc.HoughLines(ehM, lh, 1.0, PI / 180, thr)
        Imgproc.HoughLines(evM, lv, 1.0, PI / 180, thr)
        fun read(m: Mat): List<Line> = (0 until m.rows()).map { val d = m.get(it, 0); Line(d[0], d[1]) }
        val d20 = Math.toRadians(20.0); val d3 = Math.toRadians(3.0)
        var hs = nms(read(lh).filter { abs(it.theta - PI / 2) < d20 }, 6.0, d3, 20)
        var vs = nms(read(lv).filter { it.theta < d20 || it.theta > PI - d20 }, 6.0, d3, 20)
        listOf(gray, gx, gy, edges, ehM, evM, ehD, evD, lh, lv, kernel).forEach { it.release() }
        if (hs.size < 2 || vs.size < 2) return null

        val ky = { l: Line -> (l.rho - (w / 2.0) * cos(l.theta)) / sin(l.theta) }
        val kx = { l: Line -> (l.rho - (h / 2.0) * sin(l.theta)) / cos(l.theta) }
        hs = hs.sortedBy(ky); vs = vs.sortedBy(kx)

        var best: Array<Point>? = null
        var bestScore = 0.0
        for (i in hs.indices) for (j in i + 1 until hs.size) {
            if (ky(hs[j]) - ky(hs[i]) < 0.2 * h) continue
            for (a in vs.indices) for (b in a + 1 until vs.size) {
                if (kx(vs[b]) - kx(vs[a]) < 0.2 * w) continue
                val p0 = intersect(hs[i], vs[a]) ?: continue
                val p1 = intersect(hs[i], vs[b]) ?: continue
                val p2 = intersect(hs[j], vs[b]) ?: continue
                val p3 = intersect(hs[j], vs[a]) ?: continue
                val q = arrayOf(p0, p1, p2, p3)
                if (q.any { it.x < -0.01 * w || it.x > 1.01 * w || it.y < -0.01 * h || it.y > 1.01 * h }) continue
                val s0 = support(ehd, w, h, p0, p1); if (s0 < 0.6) continue
                val s2 = support(ehd, w, h, p2, p3); if (s2 < 0.6) continue
                val s1 = support(evd, w, h, p1, p2); if (s1 < 0.6) continue
                val s3 = support(evd, w, h, p3, p0); if (s3 < 0.6) continue
                val area = polyArea(q)
                val qw = (dist(p0, p1) + dist(p3, p2)) / 2
                val qh = (dist(p0, p3) + dist(p1, p2)) / 2
                val ar = max(qw, qh) / max(1.0, minOf(qw, qh))
                val dev = abs(ar - CARD_ASPECT)
                val af = if (!card) 1.0 else if (dev < 0.2) 1.0 else if (dev < 0.4) 0.6 else 0.2
                val score = area * minOf(minOf(s0, s1), minOf(s2, s3)) * af
                if (score > bestScore) { bestScore = score; best = q }
            }
        }
        val b = best ?: return null
        return if (polyArea(b) < 0.12 * w * h) null else b
    }

    // ---------------------------------------------------------------- grabcut fallback

    private fun grabCutQuad(rgba: Mat): Array<Point>? {
        val rgb = Mat()
        Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
        val w = rgb.cols(); val h = rgb.rows()
        val mb = ByteArray(w * h) { Imgproc.GC_PR_FGD.toByte() }
        val border = max(3, (0.012 * max(w, h)).toInt())
        for (y in 0 until h) for (x in 0 until w) {
            if (x < border || y < border || x >= w - border || y >= h - border) mb[y * w + x] = Imgproc.GC_BGD.toByte()
            else if (x > w * 0.3 && x < w * 0.7 && y > h * 0.3 && y < h * 0.7) mb[y * w + x] = Imgproc.GC_FGD.toByte()
        }
        val mask = Mat(h, w, CvType.CV_8U); mask.put(0, 0, mb)
        val bgd = Mat(); val fgd = Mat()
        Imgproc.grabCut(rgb, mask, Rect(), bgd, fgd, 5, Imgproc.GC_INIT_WITH_MASK)
        mask.get(0, 0, mb)
        for (i in mb.indices) {
            val v = mb[i].toInt()
            mb[i] = if (v == Imgproc.GC_FGD || v == Imgproc.GC_PR_FGD) -1 else 0
        }
        val fg = Mat(h, w, CvType.CV_8U); fg.put(0, 0, mb)
        Imgproc.morphologyEx(fg, fg, Imgproc.MORPH_OPEN, Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(5.0, 5.0)))
        Imgproc.morphologyEx(fg, fg, Imgproc.MORPH_CLOSE, Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(9.0, 9.0)))
        val contours = ArrayList<MatOfPoint>()
        Imgproc.findContours(fg, contours, Mat(), Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
        listOf(rgb, mask, bgd, fgd, fg).forEach { it.release() }
        val c = contours.maxByOrNull { Imgproc.contourArea(it) } ?: return null
        if (Imgproc.contourArea(c) < 0.12 * w * h) return null
        return contourToQuad(c)
    }

    private fun contourToQuad(c: MatOfPoint): Array<Point> {
        val hullIdx = MatOfInt()
        Imgproc.convexHull(c, hullIdx)
        val pts = c.toArray()
        val hull = MatOfPoint2f(*hullIdx.toArray().map { pts[it] }.toTypedArray())
        val peri = Imgproc.arcLength(hull, true)
        for (eps in doubleArrayOf(0.01, 0.015, 0.02, 0.03, 0.04, 0.06)) {
            val ap = MatOfPoint2f()
            Imgproc.approxPolyDP(hull, ap, eps * peri, true)
            if (ap.rows() == 4) return ap.toArray()
        }
        val rr = Imgproc.minAreaRect(hull)
        val box = arrayOfNulls<Point>(4)
        rr.points(box)
        return Array(4) { box[it]!! }
    }

    // ---------------------------------------------------------------- warp

    /** Perspective-correct the quad (TL,TR,BR,BL in bitmap coords) into a flat rectangle. */
    fun warp(src: Bitmap, quad: Array<PointF>): Bitmap {
        val q = ImageTools.order(quad)
        val wTop = hypot((q[1].x - q[0].x).toDouble(), (q[1].y - q[0].y).toDouble())
        val wBot = hypot((q[2].x - q[3].x).toDouble(), (q[2].y - q[3].y).toDouble())
        val hL = hypot((q[3].x - q[0].x).toDouble(), (q[3].y - q[0].y).toDouble())
        val hR = hypot((q[2].x - q[1].x).toDouble(), (q[2].y - q[1].y).toDouble())
        val ow = max(wTop, wBot).roundToInt().coerceAtLeast(2)
        val oh = max(hL, hR).roundToInt().coerceAtLeast(2)
        val srcPts = MatOfPoint2f(*q.map { Point(it.x.toDouble(), it.y.toDouble()) }.toTypedArray())
        val dstPts = MatOfPoint2f(Point(0.0, 0.0), Point(ow.toDouble(), 0.0), Point(ow.toDouble(), oh.toDouble()), Point(0.0, oh.toDouble()))
        val m = Imgproc.getPerspectiveTransform(srcPts, dstPts)
        val inMat = Mat(); Utils.bitmapToMat(src, inMat)
        val outMat = Mat()
        Imgproc.warpPerspective(inMat, outMat, m, Size(ow.toDouble(), oh.toDouble()), Imgproc.INTER_CUBIC, Core.BORDER_REPLICATE)
        val out = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888)
        Utils.matToBitmap(outMat, out)
        listOf(srcPts, dstPts, m, inMat, outMat).forEach { it.release() }
        return out
    }

    private fun dist(a: Point, b: Point) = hypot(a.x - b.x, a.y - b.y)

    private fun polyArea(q: Array<Point>): Double {
        var s = 0.0
        for (i in q.indices) { val a = q[i]; val b = q[(i + 1) % q.size]; s += a.x * b.y - b.x * a.y }
        return abs(s) / 2
    }
}
