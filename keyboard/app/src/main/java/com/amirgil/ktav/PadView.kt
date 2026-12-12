package com.amirgil.ktav

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View

/**
 * Writing pad. Accepts the S Pen and a finger.
 * Palm rejection: a finger touch is ignored while the pen is in use (touching or hovering in the
 * last 2 seconds), when the contact is wide like a palm, or when several fingers touch at once.
 * After the writer pauses for [idleMs], [onIdle] is called with the strokes.
 */
@SuppressLint("ViewConstructor")
class PadView(context: Context, private val onIdle: (List<List<P>>) -> Unit) : View(context) {
    var idleMs = 900L
    private val strokes = mutableListOf<MutableList<P>>()
    private var cur: MutableList<P>? = null
    private var curId = -1
    private var lastPenAt = 0L
    private val maxFingerPx = 14f * resources.displayMetrics.xdpi / 25.4f   // ~14 mm contact = palm
    private val uiHandler = Handler(Looper.getMainLooper())
    private val fire = Runnable { flush() }

    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 2.6f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val guide = Paint().apply { color = Color.rgb(225, 225, 225); strokeWidth = resources.displayMetrics.density }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(160, 160, 166); textAlign = Paint.Align.CENTER
        textSize = 20f * resources.displayMetrics.scaledDensity
    }
    private val hintPen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(190, 190, 196); style = Paint.Style.STROKE
        strokeWidth = 5f * resources.displayMetrics.density; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    var hint = "כתוב כאן"

    val isEmpty get() = strokes.isEmpty() && cur == null

    fun undo() {
        uiHandler.removeCallbacks(fire)
        if (strokes.isNotEmpty()) strokes.removeAt(strokes.size - 1)
        invalidate()
        if (strokes.isNotEmpty()) uiHandler.postDelayed(fire, idleMs)
    }

    fun clear() { uiHandler.removeCallbacks(fire); strokes.clear(); cur = null; invalidate() }

    private fun flush() {
        if (strokes.isEmpty()) return
        val copy = strokes.map { it.toList() }
        strokes.clear(); invalidate()
        onIdle(copy)
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        if (event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) lastPenAt = SystemClock.uptimeMillis()
        return super.onHoverEvent(event)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val now = SystemClock.uptimeMillis()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val tool = e.getToolType(0)
                val pen = tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER
                if (pen) lastPenAt = now
                else if (now - lastPenAt < 2000 || e.getTouchMajor(0) > maxFingerPx) return true  // palm
                uiHandler.removeCallbacks(fire)
                curId = e.getPointerId(0)
                cur = mutableListOf(P(e.x, e.y, e.eventTime))
                invalidate()
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // a second contact while writing with a finger = probably the palm or two fingers: drop the stroke
                val c = cur
                if (c != null && e.getToolType(0) != MotionEvent.TOOL_TYPE_STYLUS) { cur = null; curId = -1; invalidate() }
            }
            MotionEvent.ACTION_MOVE -> {
                val c = cur ?: return true
                val idx = e.findPointerIndex(curId)
                if (idx < 0) return true
                for (h in 0 until e.historySize) c.add(P(e.getHistoricalX(idx, h), e.getHistoricalY(idx, h), e.getHistoricalEventTime(h)))
                c.add(P(e.getX(idx), e.getY(idx), e.eventTime))
                if (e.getToolType(idx) == MotionEvent.TOOL_TYPE_STYLUS) lastPenAt = now
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val c = cur ?: return true
                if (e.getPointerId(e.actionIndex) != curId) return true
                c.add(P(e.getX(e.actionIndex), e.getY(e.actionIndex), e.eventTime))
                strokes.add(c); cur = null; curId = -1
                if (e.getToolType(e.actionIndex) == MotionEvent.TOOL_TYPE_STYLUS) lastPenAt = now
                invalidate()
                uiHandler.postDelayed(fire, idleMs)
            }
            MotionEvent.ACTION_CANCEL -> { cur = null; curId = -1; invalidate() }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (strokes.isEmpty() && cur == null) {
            // placeholder like the Samsung pad: a small scribble and "כתוב כאן"
            val cx = width / 2f; val cy = height / 2f; val u = resources.displayMetrics.density
            val p = Path().apply {
                moveTo(cx - 40 * u, cy - 4 * u)
                cubicTo(cx - 25 * u, cy - 30 * u, cx - 10 * u, cy - 34 * u, cx - 12 * u, cy - 10 * u)
                cubicTo(cx - 6 * u, cy - 30 * u, cx + 14 * u, cy - 30 * u, cx + 10 * u, cy - 8 * u)
                cubicTo(cx + 16 * u, cy - 24 * u, cx + 34 * u, cy - 22 * u, cx + 40 * u, cy - 6 * u)
            }
            canvas.drawPath(p, hintPen)
            canvas.drawText(hint, cx, cy + 34 * u, hintPaint)
            return
        }
        for (s in strokes) drawStroke(canvas, s)
        cur?.let { drawStroke(canvas, it) }
    }

    private fun drawStroke(canvas: Canvas, s: List<P>) {
        if (s.isEmpty()) return
        if (s.size == 1) { canvas.drawPoint(s[0].x, s[0].y, ink); return }
        val path = Path().apply { moveTo(s[0].x, s[0].y); for (i in 1 until s.size) lineTo(s[i].x, s[i].y) }
        canvas.drawPath(path, ink)
    }
}
