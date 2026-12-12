package com.amirgil.ktav

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The keyboard: a suggestion strip, a row of keys and a writing pad.
 * Writing pauses -> ML Kit recognises -> the top candidate is inserted;
 * tapping another suggestion replaces the inserted word(s).
 */
class KtavIme : InputMethodService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var pad: PadView
    private val sugg = mutableListOf<TextView>()
    private var lastInserted: String? = null      // what the last recognition put into the text field
    private var lastCands: List<Cand> = emptyList()

    override fun onCreate() {
        super.onCreate()
        scope.launch { try { InkEngine.ensure() } catch (_: Exception) { } }
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()

    override fun onCreateInputView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(236, 236, 238))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(6f), dp(4f), dp(6f), dp(6f))
        }

        // suggestion strip
        val strip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        sugg.clear()
        repeat(3) { i ->
            val tv = TextView(this).apply {
                textSize = 19f; gravity = Gravity.CENTER; setPadding(dp(4f), dp(6f), dp(4f), dp(6f))
                setTextColor(Color.rgb(30, 30, 30))
                if (i == 0) typeface = Typeface.DEFAULT_BOLD
                setOnClickListener { pickSuggestion(i) }
            }
            sugg.add(tv)
            strip.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(strip)

        // keys
        val keys = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun key(label: String, weight: Float, onClick: () -> Unit, onLong: (() -> Unit)? = null) {
            val b = Button(this).apply {
                text = label; textSize = 18f; isAllCaps = false
                setOnClickListener { onClick() }
                if (onLong != null) setOnLongClickListener { onLong(); true }
            }
            keys.addView(b, LinearLayout.LayoutParams(0, dp(48f), weight))
        }
        key("🌐", 1f, { switchKeyboard() }, { picker() })
        key(",", 1f, { insertPunct(",") })
        key(".", 1f, { insertPunct(".") })
        key("רווח", 3f, { commit(" ") })
        key("⏎", 1.3f, { enter() })
        key("⌫", 1.3f, { backspace() })
        root.addView(keys)

        // writing pad
        pad = PadView(this) { strokes -> recognize(strokes) }
        pad.setBackgroundColor(Color.WHITE)
        root.addView(pad, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(230f)).apply { topMargin = dp(4f) })

        showStatus(if (InkEngine.ready) "" else "מכין את מודל העברית…")
        return root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        lastInserted = null; lastCands = emptyList()
        if (::pad.isInitialized) pad.clear()
        showSuggestions()
    }

    private fun showStatus(msg: String) {
        if (sugg.isEmpty()) return
        sugg[0].text = msg; sugg[1].text = ""; sugg[2].text = ""
    }

    private fun showSuggestions() {
        for (i in 0 until 3) sugg.getOrNull(i)?.text = lastCands.getOrNull(i)?.text ?: ""
    }

    private fun recognize(strokes: List<List<P>>) {
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(40, 0)?.toString() ?: ""
        scope.launch {
            try {
                if (!InkEngine.ready) showStatus("מכין את מודל העברית…")
                val cands = InkEngine.recognize(strokes, before, pad.width.toFloat(), pad.height.toFloat())
                val top = cands.firstOrNull()?.text ?: return@launch
                val ic2 = currentInputConnection ?: return@launch
                val prev = ic2.getTextBeforeCursor(1, 0)?.toString() ?: ""
                val text = if (prev.isNotEmpty() && !prev.last().isWhitespace()) " $top" else top
                ic2.commitText(text, 1)
                lastInserted = text; lastCands = cands
                showSuggestions()
            } catch (e: Exception) {
                showStatus("שגיאה: ${e.message}")
            }
        }
    }

    private fun pickSuggestion(i: Int) {
        val c = lastCands.getOrNull(i) ?: return
        val old = lastInserted ?: return
        val ic = currentInputConnection ?: return
        // replace only if the text before the cursor is still what we inserted
        val before = ic.getTextBeforeCursor(old.length, 0)?.toString()
        if (before != old) return
        val text = (if (old.startsWith(" ")) " " else "") + c.text
        ic.beginBatchEdit()
        ic.deleteSurroundingText(old.length, 0)
        ic.commitText(text, 1)
        ic.endBatchEdit()
        lastInserted = text
    }

    private fun commit(s: String) {
        currentInputConnection?.commitText(s, 1)
        lastInserted = null
    }

    private fun insertPunct(s: String) {
        commit(s)
    }

    private fun backspace() {
        if (::pad.isInitialized && !pad.isEmpty) { pad.undo(); return }
        lastInserted = null; lastCands = emptyList(); showSuggestions()
        sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
    }

    private fun enter() {
        val info = currentInputEditorInfo
        val action = (info?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val noEnterAction = ((info?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        if (!noEnterAction && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            currentInputConnection?.performEditorAction(action)
        } else {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
        lastInserted = null
    }

    private fun switchKeyboard() {
        val switched = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) switchToPreviousInputMethod() else false
        if (!switched) picker()
    }

    private fun picker() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
    }
}
