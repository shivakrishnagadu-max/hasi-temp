package com.local.idpdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.max

/**
 * The blank stamp with a handwriting pad on top. One finger writes (signature and date, both by
 * hand); two fingers pinch to zoom and drag to move around, so small areas like the "Dt....." line
 * are easy to write on. Strokes are kept in template-pixel coordinates, so zooming never changes the
 * result and the final image is rendered at the template's full resolution.
 */
class StampSignView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    var template: Bitmap? = null
        private set
    private val strokes = ArrayList<ArrayList<PointF>>()
    private var current: ArrayList<PointF>? = null

    var onChange: (() -> Unit)? = null

    private val dp = resources.displayMetrics.density
    private var fitScale = 1f
    private var scale = 1f
    private var offX = 0f
    private var offY = 0f
    private val maxZoom = 8f

    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(180, 188, 200); style = Paint.Style.STROKE; strokeWidth = 1.5f * dp
    }

    /** True from a second finger touching until all fingers are lifted: no writing in that time. */
    private var gesture = false
    private var lastMidX = 0f
    private var lastMidY = 0f

    private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            zoomAround(d.scaleFactor, d.focusX, d.focusY)
            return true
        }
    })

    fun setTemplate(b: Bitmap) {
        template = b
        fit(); invalidate()
    }

    fun hasInk() = strokes.any { it.size > 1 }

    fun clearInk() { strokes.clear(); current = null; invalidate(); onChange?.invoke() }

    fun undo() { if (strokes.isNotEmpty()) strokes.removeAt(strokes.size - 1); invalidate(); onChange?.invoke() }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { fit() }

    /** Show the whole stamp. */
    fun fit() {
        val t = template ?: return
        if (width == 0 || height == 0) return
        val pad = 8 * dp
        fitScale = minOf((width - 2 * pad) / t.width, (height - 2 * pad) / t.height)
        scale = fitScale
        offX = (width - t.width * scale) / 2
        offY = (height - t.height * scale) / 2
        invalidate()
    }

    /** Zoom by [factor] keeping screen point (fx, fy) still. */
    fun zoomAround(factor: Float, fx: Float = width / 2f, fy: Float = height / 2f) {
        val ns = (scale * factor).coerceIn(fitScale, fitScale * maxZoom)
        val k = ns / scale
        offX = fx - (fx - offX) * k
        offY = fy - (fy - offY) * k
        scale = ns
        clampPan()
        invalidate()
    }

    /** Keep at least part of the stamp on screen; centre it when it is smaller than the view. */
    private fun clampPan() {
        val t = template ?: return
        val w = t.width * scale; val h = t.height * scale
        val m = 24 * dp
        offX = if (w <= width) (width - w) / 2 else offX.coerceIn(width - w - m, m)
        offY = if (h <= height) (height - h) / 2 else offY.coerceIn(height - h - m, m)
    }

    private fun inkPaint(templateW: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = INK
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = max(2f, templateW / 300f)
    }

    private fun drawInk(c: Canvas, t: Bitmap) {
        val ink = inkPaint(t.width)
        for (s in strokes + listOfNotNull(current)) {
            if (s.isEmpty()) continue
            if (s.size == 1) { c.drawPoint(s[0].x, s[0].y, ink); continue }
            val p = Path().apply {
                moveTo(s[0].x, s[0].y)
                for (i in 1 until s.size) {
                    val a = s[i - 1]; val b = s[i]
                    quadTo(a.x, a.y, (a.x + b.x) / 2, (a.y + b.y) / 2)
                }
                lineTo(s.last().x, s.last().y)
            }
            c.drawPath(p, ink)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val t = template ?: return
        canvas.save()
        canvas.translate(offX, offY)
        canvas.scale(scale, scale)
        canvas.drawBitmap(t, 0f, 0f, bmpPaint)
        drawInk(canvas, t)
        canvas.restore()
        canvas.drawRect(offX, offY, offX + t.width * scale, offY + t.height * scale, frame)
    }

    /** Final picture at template resolution: stamp + handwriting. */
    fun render(): Bitmap {
        val t = template ?: error("No stamp template")
        val out = Bitmap.createBitmap(t.width, t.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.WHITE)
        c.drawBitmap(t, 0f, 0f, bmpPaint)
        drawInk(c, t)
        return out
    }

    private fun toT(x: Float, y: Float) = PointF((x - offX) / scale, (y - offY) / scale)

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (template == null) return false
        scaler.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                gesture = false
                current = arrayListOf(toT(e.x, e.y))
                invalidate()
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // Second finger: this is a zoom/move, not writing. Drop the stroke just started.
                gesture = true
                current = null
                lastMidX = (e.getX(0) + e.getX(1)) / 2
                lastMidY = (e.getY(0) + e.getY(1)) / 2
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (gesture) {
                    if (e.pointerCount >= 2) {
                        val mx = (e.getX(0) + e.getX(1)) / 2
                        val my = (e.getY(0) + e.getY(1)) / 2
                        offX += mx - lastMidX; offY += my - lastMidY
                        lastMidX = mx; lastMidY = my
                        clampPan()
                    }
                } else {
                    val cur = current ?: return true
                    for (i in 0 until e.historySize) cur += toT(e.getHistoricalX(i), e.getHistoricalY(i))
                    cur += toT(e.x, e.y)
                }
                invalidate()
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // Re-anchor the pan on the fingers that remain.
                if (e.pointerCount > 2) {
                    val keep = (0 until e.pointerCount).filter { it != e.actionIndex }.take(2)
                    lastMidX = (e.getX(keep[0]) + e.getX(keep[1])) / 2
                    lastMidY = (e.getY(keep[0]) + e.getY(keep[1])) / 2
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!gesture) current?.let { strokes += it }
                current = null
                gesture = false
                invalidate()
                onChange?.invoke()
            }
            MotionEvent.ACTION_CANCEL -> {
                current = null; gesture = false; invalidate()
            }
        }
        return true
    }

    companion object {
        /** Blue ball-point pen colour. */
        val INK = Color.rgb(24, 42, 140)
    }
}
