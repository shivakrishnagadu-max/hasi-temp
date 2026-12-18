package com.local.idpdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.max

/**
 * The blank stamp with a signature pad on top. The customer signs with a finger anywhere on the
 * stamp; the date (typed in by the operator) is drawn as a label that can be dragged into place.
 * Strokes and the date are kept in template-pixel coordinates so the final image is rendered at
 * the template's full resolution.
 */
class StampSignView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    var template: Bitmap? = null
        private set
    private val strokes = ArrayList<ArrayList<PointF>>()
    private var current: ArrayList<PointF>? = null

    var dateText: String = ""
        set(v) { field = v; invalidate() }
    /** Date label position (left, baseline) as a fraction of the template size. */
    var dateX = 0.30f
    var dateY = 0.93f
    /** Date text height as a fraction of the template height. */
    var dateSize = 0.085f

    var onChange: (() -> Unit)? = null

    private val dp = resources.displayMetrics.density
    private var scale = 1f
    private var offX = 0f
    private var offY = 0f
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(180, 188, 200); style = Paint.Style.STROKE; strokeWidth = 1.5f * dp
    }
    private val dateBox = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 232, 119, 46); style = Paint.Style.STROKE; strokeWidth = 1.5f * dp
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(6 * dp, 4 * dp), 0f)
    }

    private var draggingDate = false
    private var lastX = 0f
    private var lastY = 0f

    fun setTemplate(b: Bitmap) {
        template = b
        fit(); invalidate()
    }

    fun hasSignature() = strokes.any { it.size > 1 }

    fun clearSignature() { strokes.clear(); current = null; invalidate(); onChange?.invoke() }

    fun undo() { if (strokes.isNotEmpty()) strokes.removeAt(strokes.size - 1); invalidate(); onChange?.invoke() }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { fit() }

    private fun fit() {
        val t = template ?: return
        if (width == 0 || height == 0) return
        val pad = 8 * dp
        scale = minOf((width - 2 * pad) / t.width, (height - 2 * pad) / t.height)
        offX = (width - t.width * scale) / 2
        offY = (height - t.height * scale) / 2
    }

    private fun inkPaint(templateW: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = INK
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = max(2f, templateW / 260f)
    }

    private fun datePaint(templateH: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = INK
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        textSize = max(8f, templateH * dateSize)
    }

    /** Draw strokes + date in template coordinates onto [c]. */
    private fun drawContent(c: Canvas, t: Bitmap) {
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
        if (dateText.isNotEmpty()) c.drawText(dateText, dateX * t.width, dateY * t.height, datePaint(t.height))
    }

    private fun dateBounds(t: Bitmap): RectF {
        val p = datePaint(t.height)
        val w = p.measureText(dateText.ifEmpty { "00-00-0000" })
        val x = dateX * t.width; val y = dateY * t.height
        return RectF(x, y - p.textSize, x + w, y + p.textSize * 0.25f)
    }

    override fun onDraw(canvas: Canvas) {
        val t = template ?: return
        canvas.save()
        canvas.translate(offX, offY)
        canvas.scale(scale, scale)
        canvas.drawBitmap(t, 0f, 0f, bmpPaint)
        drawContent(canvas, t)
        canvas.restore()
        canvas.drawRect(offX, offY, offX + t.width * scale, offY + t.height * scale, frame)
        if (dateText.isNotEmpty()) {
            val r = dateBounds(t)
            canvas.drawRect(offX + r.left * scale - 4 * dp, offY + r.top * scale - 4 * dp,
                offX + r.right * scale + 4 * dp, offY + r.bottom * scale + 4 * dp, dateBox)
        }
    }

    /** Final picture at template resolution: stamp + signature + date. */
    fun render(): Bitmap {
        val t = template ?: error("No stamp template")
        val out = Bitmap.createBitmap(t.width, t.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.WHITE)
        c.drawBitmap(t, 0f, 0f, bmpPaint)
        drawContent(c, t)
        return out
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val t = template ?: return false
        val x = (e.x - offX) / scale
        val y = (e.y - offY) / scale
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val r = dateBounds(t)
                val slop = 14 * dp / scale
                draggingDate = dateText.isNotEmpty() &&
                    RectF(r.left - slop, r.top - slop, r.right + slop, r.bottom + slop).contains(x, y)
                lastX = x; lastY = y
                if (!draggingDate) current = arrayListOf(PointF(x, y))
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (draggingDate) {
                    dateX = (dateX + (x - lastX) / t.width).coerceIn(0f, 0.95f)
                    dateY = (dateY + (y - lastY) / t.height).coerceIn(0.05f, 1f)
                    lastX = x; lastY = y
                } else {
                    val cur = current ?: return true
                    for (i in 0 until e.historySize) {
                        cur += PointF((e.getHistoricalX(i) - offX) / scale, (e.getHistoricalY(i) - offY) / scale)
                    }
                    cur += PointF(x, y)
                }
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (draggingDate) {
                    draggingDate = false
                } else {
                    current?.let { strokes += it }
                    current = null
                }
                invalidate()
                onChange?.invoke()
            }
        }
        return true
    }

    companion object {
        /** Blue ball-point pen colour. */
        val INK = Color.rgb(24, 42, 140)
    }
}
