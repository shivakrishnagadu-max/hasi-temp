package com.local.idpdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

/**
 * Shows a photo with a draggable 4-corner crop frame. Corners and edge midpoints can be dragged;
 * a magnifier shows the area under the finger so the frame can be placed exactly on the card edge.
 */
class CropView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    var bitmap: Bitmap? = null
        private set
    /** Corners TL, TR, BR, BL in bitmap pixel coordinates. */
    var quad: Array<PointF> = Array(4) { PointF() }
        private set

    private val dp = resources.displayMetrics.density
    private var scale = 1f
    private var offX = 0f
    private var offY = 0f
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val shade = Paint().apply { color = Color.argb(140, 0, 0, 0) }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 200, 120); strokeWidth = 2.5f * dp; style = Paint.Style.STROKE
    }
    private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val handleRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 200, 120); strokeWidth = 3f * dp; style = Paint.Style.STROKE
    }
    private val loupeRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; strokeWidth = 3f * dp; style = Paint.Style.STROKE
    }
    private val cross = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.RED; strokeWidth = 1.5f * dp }

    private var dragCorner = -1
    private var dragEdge = -1
    private var lastX = 0f
    private var lastY = 0f
    private var focus: PointF? = null

    fun setImage(b: Bitmap, corners: Array<PointF>) {
        bitmap = b
        quad = Array(4) { PointF(corners[it].x, corners[it].y) }
        fit()
        invalidate()
    }

    fun setQuad(corners: Array<PointF>) {
        quad = Array(4) { PointF(corners[it].x, corners[it].y) }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { fit() }

    private fun fit() {
        val b = bitmap ?: return
        if (width == 0 || height == 0) return
        val pad = 28 * dp
        scale = minOf((width - 2 * pad) / b.width, (height - 2 * pad) / b.height)
        offX = (width - b.width * scale) / 2
        offY = (height - b.height * scale) / 2
    }

    private fun vx(x: Float) = x * scale + offX
    private fun vy(y: Float) = y * scale + offY

    override fun onDraw(canvas: Canvas) {
        val b = bitmap ?: return
        val dst = RectF(offX, offY, offX + b.width * scale, offY + b.height * scale)
        canvas.drawBitmap(b, null, dst, bmpPaint)

        val path = Path().apply {
            moveTo(vx(quad[0].x), vy(quad[0].y))
            for (i in 1..3) lineTo(vx(quad[i].x), vy(quad[i].y))
            close()
        }
        canvas.save()
        canvas.clipOutPath(path)
        canvas.drawRect(dst, shade)
        canvas.restore()
        canvas.drawPath(path, linePaint)

        for (i in 0..3) {
            val a = quad[i]; val c = quad[(i + 1) % 4]
            val mx = vx((a.x + c.x) / 2); val my = vy((a.y + c.y) / 2)
            canvas.drawCircle(mx, my, 6 * dp, handleFill)
            canvas.drawCircle(mx, my, 6 * dp, handleRing)
        }
        for (p in quad) {
            canvas.drawCircle(vx(p.x), vy(p.y), 10 * dp, handleFill)
            canvas.drawCircle(vx(p.x), vy(p.y), 10 * dp, handleRing)
        }
        focus?.let { drawLoupe(canvas, b, it) }
    }

    private fun drawLoupe(canvas: Canvas, b: Bitmap, p: PointF) {
        val r = 62 * dp
        val zoom = 3f
        val fingerX = vx(p.x)
        val cx = if (fingerX > width / 2f) r + 12 * dp else width - r - 12 * dp
        val cy = r + 12 * dp
        val clip = Path().apply { addCircle(cx, cy, r, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(clip)
        canvas.drawColor(Color.DKGRAY)
        val s = scale * zoom
        val m = Matrix().apply {
            postScale(s, s)
            postTranslate(cx - p.x * s, cy - p.y * s)
        }
        canvas.drawBitmap(b, m, bmpPaint)
        // quad edges inside the loupe
        val pth = Path().apply {
            moveTo(cx + (quad[0].x - p.x) * s, cy + (quad[0].y - p.y) * s)
            for (i in 1..3) lineTo(cx + (quad[i].x - p.x) * s, cy + (quad[i].y - p.y) * s)
            close()
        }
        canvas.drawPath(pth, linePaint)
        canvas.drawLine(cx - 10 * dp, cy, cx + 10 * dp, cy, cross)
        canvas.drawLine(cx, cy - 10 * dp, cx, cy + 10 * dp, cross)
        canvas.restore()
        canvas.drawCircle(cx, cy, r, loupeRing)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val b = bitmap ?: return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragCorner = -1; dragEdge = -1
                var bestD = 44 * dp
                for (i in 0..3) {
                    val d = hypot(vx(quad[i].x) - e.x, vy(quad[i].y) - e.y)
                    if (d < bestD) { bestD = d; dragCorner = i }
                }
                if (dragCorner < 0) {
                    var bestE = 36 * dp
                    for (i in 0..3) {
                        val a = quad[i]; val c = quad[(i + 1) % 4]
                        val d = hypot(vx((a.x + c.x) / 2) - e.x, vy((a.y + c.y) / 2) - e.y)
                        if (d < bestE) { bestE = d; dragEdge = i }
                    }
                }
                lastX = e.x; lastY = e.y
                if (dragCorner < 0 && dragEdge < 0) return false
                parent?.requestDisallowInterceptTouchEvent(true)
                focus = if (dragCorner >= 0) quad[dragCorner] else midpoint(dragEdge)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (e.x - lastX) / scale
                val dy = (e.y - lastY) / scale
                lastX = e.x; lastY = e.y
                if (dragCorner >= 0) {
                    move(quad[dragCorner], dx, dy, b)
                    focus = quad[dragCorner]
                } else if (dragEdge >= 0) {
                    move(quad[dragEdge], dx, dy, b)
                    move(quad[(dragEdge + 1) % 4], dx, dy, b)
                    focus = midpoint(dragEdge)
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragCorner = -1; dragEdge = -1; focus = null
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    private fun midpoint(i: Int): PointF {
        val a = quad[i]; val c = quad[(i + 1) % 4]
        return PointF((a.x + c.x) / 2, (a.y + c.y) / 2)
    }

    private fun move(p: PointF, dx: Float, dy: Float, b: Bitmap) {
        p.x = (p.x + dx).coerceIn(0f, b.width.toFloat())
        p.y = (p.y + dy).coerceIn(0f, b.height.toFloat())
    }
}
