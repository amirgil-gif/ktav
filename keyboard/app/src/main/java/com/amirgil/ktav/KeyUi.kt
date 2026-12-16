package com.amirgil.ktav

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** Colours close to the Samsung keyboard's light theme. */
object KeyColors {
    val BG = Color.rgb(233, 233, 236)
    val KEY = Color.WHITE
    val KEY_PRESSED = Color.rgb(205, 205, 210)
    val FN = Color.rgb(214, 216, 221)
    val FN_PRESSED = Color.rgb(188, 190, 196)
    val TEXT = Color.rgb(28, 28, 30)
    val HINT = Color.rgb(130, 130, 136)
    val ACCENT = Color.rgb(47, 93, 138)
}

/** One key: a big label, an optional small hint in the corner (the long-press character). */
@SuppressLint("ViewConstructor")
class KeyView(
    context: Context,
    label: String,
    hint: String?,
    fn: Boolean,
    textSp: Float,
    radiusDp: Float = 9f
) : FrameLayout(context) {
    val main = TextView(context)
    private val hintView: TextView?

    init {
        val d = resources.displayMetrics.density
        val r = radiusDp * d
        fun shape(c: Int) = GradientDrawable().apply { cornerRadius = r; setColor(c) }
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), shape(if (fn) KeyColors.FN_PRESSED else KeyColors.KEY_PRESSED))
            addState(intArrayOf(), shape(if (fn) KeyColors.FN else KeyColors.KEY))
        }
        elevation = 1f * d
        main.text = label
        main.setTextColor(KeyColors.TEXT)
        if (label == "↵" || label == "⌫") { main.typeface = android.graphics.Typeface.DEFAULT_BOLD; main.setTextColor(android.graphics.Color.BLACK) }
        main.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp)
        main.gravity = Gravity.CENTER
        main.includeFontPadding = false
        addView(main, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        hintView = if (hint != null) TextView(context).apply {
            text = hint
            setTextColor(KeyColors.HINT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, (3 * d).toInt(), (7 * d).toInt(), 0)
        } else null
        hintView?.let { addView(it, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END)) }
        isClickable = true
        isHapticFeedbackEnabled = false
    }

    fun setLabel(s: String) { main.text = s }
    fun setHint(s: String?) { hintView?.text = s ?: "" }
}

/** Helpers for building rows of keys and wiring touch behaviour. */
class KeyFactory(private val context: Context, private val prefs: Prefs) {
    private val d = context.resources.displayMetrics.density
    private val gap = (3 * d).toInt()
    private val ui = Handler(Looper.getMainLooper())

    fun px(dp: Float) = (dp * d).toInt()

    fun row(heightDp: Float): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(heightDp))
    }

    fun spacer(row: LinearLayout, weight: Float) {
        row.addView(View(context), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight))
    }

    fun haptic(v: View) {
        if (prefs.haptics) v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP, HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING)
    }

    /**
     * Adds a key to [row].
     * @param repeat if true, holding the key repeats [onTap] (backspace, arrows)
     */
    fun key(
        row: LinearLayout, label: String, weight: Float, fn: Boolean = false, hint: String? = null,
        textSp: Float = 22f, repeat: Boolean = false, radiusDp: Float = 9f,
        onLong: (() -> Unit)? = null, onTap: () -> Unit
    ): KeyView {
        val k = KeyView(context, label, hint, fn, textSp, radiusDp)
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight).apply {
            setMargins(gap, gap, gap, gap)
        }
        row.addView(k, lp)
        wire(k, repeat, onLong, onTap)
        return k
    }

    /** Space bar: tap = [onTap]; swipe left or right = [onSwipe] (switch language). */
    @SuppressLint("ClickableViewAccessibility")
    fun spaceKey(row: LinearLayout, label: String, weight: Float, textSp: Float, onSwipe: () -> Unit, onTap: () -> Unit): KeyView {
        val k = KeyView(context, label, null, false, textSp)
        row.addView(k, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight).apply { setMargins(gap, gap, gap, gap) })
        var downX = 0f
        val swipePx = 36f * d
        k.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.x; v.isPressed = true }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false; haptic(v)
                    if (kotlin.math.abs(e.x - downX) > swipePx) onSwipe() else onTap()
                }
                MotionEvent.ACTION_CANCEL -> v.isPressed = false
            }
            true
        }
        return k
    }

    @SuppressLint("ClickableViewAccessibility")
    fun wire(v: View, repeat: Boolean, onLong: (() -> Unit)?, onTap: () -> Unit) {
        if (repeat) {
            var r: Runnable? = null
            v.setOnTouchListener { view, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        view.isPressed = true; haptic(view); onTap()
                        val rr = object : Runnable { override fun run() { onTap(); ui.postDelayed(this, 55) } }
                        r = rr; ui.postDelayed(rr, 420)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        view.isPressed = false; r?.let { ui.removeCallbacks(it) }; r = null
                    }
                }
                true
            }
        } else {
            v.setOnClickListener { haptic(it); onTap() }
            if (onLong != null) v.setOnLongClickListener { haptic(it); onLong(); true }
        }
    }
}

/**
 * Enter key in a gentle L shape: the bottom part sits in the bottom row, the right part
 * rises a little ([stepPx]) under the right-hand column ([topWidthPx] wide).
 */
@SuppressLint("ViewConstructor")
class EnterKeyView(context: Context, private val stepPx: Int, private val topWidthPx: Int) : View(context) {
    private val d = resources.displayMetrics.density
    private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val glyph = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK; textAlign = android.graphics.Paint.Align.CENTER
        typeface = android.graphics.Typeface.DEFAULT_BOLD; textSize = 22f * resources.displayMetrics.scaledDensity
    }
    private val path = android.graphics.Path()

    init { isClickable = true; isHapticFeedbackEnabled = false; elevation = 1f * d }

    override fun drawableStateChanged() { super.drawableStateChanged(); invalidate() }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val m = 3f * d                     // same gap as the other keys
        val r = 9f * d                     // outer corner radius, like the other keys
        val rs = 6f * d                    // smaller radius on the step
        val ri = 4f * d                    // inner (concave) corner
        val left = m; val right = w - m; val top = m; val bottom = h - m
        val mid = stepPx + m               // top edge of the wide bottom part
        val tx = (w - topWidthPx + m).coerceAtLeast(left + r)   // left edge of the raised part
        path.reset()
        path.moveTo(tx + rs, top)
        path.lineTo(right - r, top); path.quadTo(right, top, right, top + r)
        path.lineTo(right, bottom - r); path.quadTo(right, bottom, right - r, bottom)
        path.lineTo(left + r, bottom); path.quadTo(left, bottom, left, bottom - r)
        path.lineTo(left, mid + rs); path.quadTo(left, mid, left + rs, mid)
        path.lineTo(tx - ri, mid); path.quadTo(tx, mid, tx, mid - ri)
        path.lineTo(tx, top + rs); path.quadTo(tx, top, tx + rs, top)
        path.close()
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        super.onDraw(canvas)
        fill.color = if (isPressed) KeyColors.FN_PRESSED else KeyColors.FN
        canvas.drawPath(path, fill)
        val cy = (stepPx + height) / 2f - (glyph.descent() + glyph.ascent()) / 2f
        canvas.drawText("↵", width / 2f, cy, glyph)
    }

    /** only the L shape is the key; taps in the empty corner fall through */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            val inStep = e.y < stepPx
            if (inStep && e.x < width - topWidthPx) return false
        }
        return super.onTouchEvent(e)
    }
}
