package com.amirgil.ktav

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.SystemClock
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.os.Handler
import android.os.Looper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The keyboard, laid out like the Samsung keyboard:
 *  - top bar: ⚙ settings, 🎤 voice typing, and in the middle either word suggestions or a "הדבק" chip
 *  - body: handwriting pad (default) or a typing keyboard (Hebrew / English / symbols)
 */
class KtavIme : InputMethodService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var prefs: Prefs
    private lateinit var kf: KeyFactory

    private lateinit var root: LinearLayout
    private lateinit var middle: FrameLayout          // suggestions or paste chip
    private lateinit var body: FrameLayout
    private var pad: PadView? = null

    private var mode = "hw"                            // hw | he | en | sym
    private var shift = false
    private var capsLock = false
    private var lastShiftTap = 0L
    private val shiftable = mutableListOf<Pair<KeyView, String>>()   // keys whose label changes with shift
    private var shiftKey: KeyView? = null

    private var lastInserted: String? = null           // text the last recognition inserted
    private var lastCands: List<Cand> = emptyList()

    /** one recognition: what was inserted, the other candidates, and the ink */
    private data class Rec(val text: String, val cands: List<String>, val ink: List<List<P>>, val lang: String)
    private val history = ArrayDeque<Rec>()

    /** suggestions for the word the cursor is in (tap-a-word correction) */
    private var wordSugs: List<String> = emptyList()
    private var wordSrc: List<String> = emptyList()      // "alt" (from the recognition) or "dict" per suggestion
    private var wordAt: Triple<String, Int, Int>? = null // word, letters before cursor, letters after cursor
    private var wordRec: Pair<Rec, Int>? = null          // recognition the word came from, and its index there
    private var ignoreSelUntil = 0L

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { refreshTopBar() }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        kf = KeyFactory(this, prefs)
        scope.launch { try { InkEngine.ensure() } catch (_: Exception) { } }
        scope.launch { try { Spell.load(this@KtavIme) } catch (_: Exception) { } }
        scope.launch { try { InkEngine.ensure("en") } catch (_: Exception) { } }   // English model for mixed writing (downloads once)
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).addPrimaryClipChangedListener(clipListener)
    }

    override fun onDestroy() {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).removePrimaryClipChangedListener(clipListener)
        scope.cancel(); super.onDestroy()
    }

    /** never take over the whole screen in landscape */
    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onCreateInputView(): View {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(KeyColors.BG)
            setPadding(kf.px(4f), 0, kf.px(4f), kf.px(4f))
        }
        root.addView(buildTopBar())
        body = FrameLayout(this)
        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        mode = prefs.mode
        showMode(mode)
        return root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        lastInserted = null; lastCands = emptyList()
        pad?.clear()
        val cls = (info?.inputType ?: 0) and InputType.TYPE_MASK_CLASS
        if (::body.isInitialized) {
            if (cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE) showMode("sym", remember = false)
            else if (mode != prefs.mode) showMode(prefs.mode)
        }
        refreshTopBar()
    }

    // ------------------------------------------------------------------ top bar

    private fun buildTopBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            gravity = Gravity.CENTER_VERTICAL
        }
        fun icon(s: String, onTap: () -> Unit) = TextView(this).apply {
            text = s; setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f); gravity = Gravity.CENTER
            setPadding(kf.px(8f), 0, kf.px(8f), 0)
            setTextColor(KeyColors.TEXT)
            setOnClickListener { kf.haptic(it); onTap() }
        }.also { bar.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { marginEnd = kf.px(10f) }) }
        icon("⚙") { openSettings() }
        icon("⟳") { startActivity(Intent(this, UpdateActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        icon("🎤") { voiceTyping() }
        icon("📅") { insertDateHtml() }
        middle = FrameLayout(this)
        bar.addView(middle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        bar.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, kf.px(40f))
        return bar
    }

    /** middle of the top bar: recognition alternatives, else tap-a-word suggestions, else a paste chip */
    private fun refreshTopBar() {
        if (!::middle.isInitialized) return
        middle.removeAllViews()
        if (lastCands.isNotEmpty()) { middle.addView(suggestionsView(lastCands.map { it.text }) { pickSuggestion(it) }); return }
        if (wordSugs.isNotEmpty()) { middle.addView(suggestionsView(wordSugs) { replaceWord(it) }); return }
        clipChip()?.let { middle.addView(it, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, kf.px(32f), Gravity.CENTER)) }
    }

    private fun suggestionsView(items: List<String>, onPick: (Int) -> Unit): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutDirection = View.LAYOUT_DIRECTION_RTL }
        val n = minOf(4, items.size)
        for (i in 0 until n) {
            val tv = TextView(this).apply {
                text = items[i]
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f); gravity = Gravity.CENTER
                setTextColor(KeyColors.TEXT); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                if (i == 0) typeface = Typeface.DEFAULT_BOLD
                setOnClickListener { kf.haptic(it); onPick(i) }
            }
            row.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            if (i < n - 1) row.addView(View(this).apply { setBackgroundColor(Color.rgb(200, 200, 205)) },
                LinearLayout.LayoutParams(kf.px(1f), kf.px(22f)).apply { gravity = Gravity.CENTER_VERTICAL })
        }
        return row
    }

    /** the most recent clipboard text, if copied in the last 30 minutes and not dismissed */
    private fun clipChip(): View? {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = try { cm.primaryClip } catch (_: Exception) { null } ?: return null
        if (clip.itemCount == 0) return null
        val text = clip.getItemAt(0).coerceToText(this)?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return null
        val stamp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) clip.description.timestamp else 0L
        if (stamp != 0L && (stamp == prefs.dismissedClip || SystemClock.elapsedRealtime() - stamp > 30 * 60_000L)) return null
        val chip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; layoutDirection = View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(kf.px(14f), 0, kf.px(6f), 0)
            background = GradientDrawable().apply { cornerRadius = kf.px(19f).toFloat(); setColor(Color.WHITE) }
        }
        chip.addView(TextView(this).apply {
            val preview = text.replace('\n', ' ').let { if (it.length > 28) it.take(28) + "…" else it }
            this.text = "הדבק: $preview"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); setTextColor(KeyColors.TEXT); maxLines = 1
            setOnClickListener {
                kf.haptic(it)
                // ask the app to paste itself, so formatting (colour, size, bold) is kept; plain text as a fallback
                val ic = currentInputConnection
                val styled = clip.getItemAt(0).coerceToStyledText(this@KtavIme)
                if (ic != null && !ic.performContextMenuAction(android.R.id.paste)) ic.commitText(styled, 1)
                clearSuggestions()
            }
        })
        chip.addView(TextView(this).apply {
            this.text = "  ✕"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); setTextColor(KeyColors.HINT)
            setPadding(kf.px(8f), 0, kf.px(8f), 0)
            setOnClickListener { prefs.dismissedClip = stamp; refreshTopBar() }
        })
        return chip
    }

    // ------------------------------------------------------------------ date header

    private val dateBlue = Color.rgb(29, 78, 216)
    private fun today() = SimpleDateFormat("dd.MM.yyyy", Locale.US).format(Date())

    /** Method A: send the text with its formatting attached (spans). */
    private fun insertDateSpans() {
        val ic = currentInputConnection ?: return
        val size = prefs.dateSize
        val sb = SpannableStringBuilder()
        val d = today()
        sb.append(d)
        sb.setSpan(ForegroundColorSpan(dateBlue), 0, d.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(StyleSpan(Typeface.BOLD), 0, d.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(AbsoluteSizeSpan(size, true), 0, d.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val start = sb.length
        sb.append("\n\n")
        sb.setSpan(ForegroundColorSpan(Color.BLACK), start, sb.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        sb.setSpan(AbsoluteSizeSpan(size, true), start, sb.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        ic.commitText(sb, 1)
        clearSuggestions()
    }

    /**
     * Method B: put formatted (HTML) text on the clipboard, ask the app to paste it,
     * then put back whatever was on the clipboard before.
     */
    private fun insertDateHtml() {
        val ic = currentInputConnection ?: return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val previous = try { cm.primaryClip } catch (_: Exception) { null }
        val d = today(); val size = prefs.dateSize
        // colour given twice (old <font color> and CSS) because apps read different forms
        val html = "<p dir=\"rtl\"><font color=\"#1D4ED8\"><span style=\"color:#1D4ED8;font-size:${size}pt\"><b>$d</b></span></font></p>" +
            "<p dir=\"rtl\"><span style=\"color:#000000;font-size:${size}pt\">\u200B</span></p>"
        cm.setPrimaryClip(ClipData.newHtmlText("ktav-date", "$d\n", html))
        if (!ic.performContextMenuAction(android.R.id.paste)) ic.commitText("$d\n", 1)
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                if (previous != null) cm.setPrimaryClip(previous) else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) cm.clearPrimaryClip()
                // do not offer the restored item as a fresh "paste" chip
                prefs.dismissedClip = cm.primaryClip?.description?.timestamp ?: 0L
            } catch (_: Exception) { }
            refreshTopBar()
        }, 900)
        clearSuggestions()
    }

    private fun openSettings() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** switch to a voice-typing keyboard (e.g. Google voice typing) if one is enabled */
    private fun voiceTyping() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        for (imi in imm.enabledInputMethodList) {
            for (st in imm.getEnabledInputMethodSubtypeList(imi, true)) {
                if (st.mode == "voice") {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) switchInputMethod(imi.id, st)
                    else imm.showInputMethodPicker()
                    return
                }
            }
        }
        Toast.makeText(this, "לא נמצאה הקלדה קולית פעילה", Toast.LENGTH_SHORT).show()
    }

    // ------------------------------------------------------------------ tap-a-word corrections

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candStart: Int, candEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candStart, candEnd)
        if (SystemClock.uptimeMillis() < ignoreSelUntil) return
        val ic = currentInputConnection ?: return
        if (newSelStart != newSelEnd) { setWordSugs(emptyList(), emptyList(), null, null); return }
        val before = ic.getTextBeforeCursor(40, 0)?.toString() ?: ""
        val after = ic.getTextAfterCursor(40, 0)?.toString() ?: ""
        // the cursor is still right after what we just inserted: keep the recognition alternatives
        val li = lastInserted
        if (li != null && before.endsWith(li) && (after.isEmpty() || !after[0].isLetterOrDigit())) return
        if (lastCands.isNotEmpty()) { lastCands = emptyList(); lastInserted = null }
        val pre = before.takeLastWhile { it.isLetterOrDigit() }
        val post = after.takeWhile { it.isLetterOrDigit() }
        val w = pre + post
        if (w.length < 2) { setWordSugs(emptyList(), emptyList(), null, null); return }
        val sugs = mutableListOf<String>(); val src = mutableListOf<String>()
        // 1) what else the recogniser thought this word could be
        var found: Pair<Rec, Int>? = null
        for (r in history.reversed()) {
            val toks = r.text.split(' ')
            val k = toks.indexOf(w)
            if (k < 0) continue
            found = r to k
            for (c in r.cands) {
                val ct = c.split(' ')
                if (ct.size == toks.size && ct[k] != w && ct[k] !in sugs) { sugs.add(ct[k]); src.add("alt") }
            }
            break
        }
        // 2) similar common words
        for (d in Spell.suggest(w, 6)) if (d !in sugs && sugs.size < 4) { sugs.add(d); src.add("dict") }
        setWordSugs(sugs.take(4), src.take(4), Triple(w, pre.length, post.length), found)
    }

    private fun setWordSugs(s: List<String>, src: List<String>, at: Triple<String, Int, Int>?, rec: Pair<Rec, Int>?) {
        val changed = s != wordSugs
        wordSugs = s; wordSrc = src; wordAt = at; wordRec = rec
        if (changed) refreshTopBar()
    }

    private fun replaceWord(i: Int) {
        val nw = wordSugs.getOrNull(i) ?: return
        val (w, nBefore, nAfter) = wordAt ?: return
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(nBefore, 0)?.toString() ?: ""
        val after = ic.getTextAfterCursor(nAfter, 0)?.toString() ?: ""
        if (before + after != w) return   // text changed meanwhile
        ignoreSelUntil = SystemClock.uptimeMillis() + 400
        ic.beginBatchEdit(); ic.deleteSurroundingText(nBefore, nAfter); ic.commitText(nw, 1); ic.endBatchEdit()
        val rec = wordRec
        val single = rec != null && rec.first.text.split(' ').size == 1
        CorrectionLog.add(
            this, w, nw, wordSrc.getOrElse(i) { "dict" },
            ink = rec?.first?.ink, recText = rec?.first?.text, recIndex = rec?.second,
            lang = rec?.first?.lang ?: "he"
        )
        if (rec != null) {
            // keep the history in step with the text, so a second tap on the word works
            val toks = rec.first.text.split(' ').toMutableList(); toks[rec.second] = nw
            val idx = history.indexOf(rec.first)
            if (idx >= 0) history[idx] = rec.first.copy(text = toks.joinToString(" "))
        }
        if (!single) { /* multi-word recognition: ink is the whole phrase; recIndex says which word */ }
        setWordSugs(emptyList(), emptyList(), null, null)
    }

    // ------------------------------------------------------------------ modes

    private fun showMode(m: String, remember: Boolean = true) {
        mode = m
        if (remember) { prefs.mode = m; if (m == "he" || m == "en") prefs.letters = m }
        body.removeAllViews(); shiftable.clear(); shiftKey = null; shift = false; capsLock = false
        pad = null
        body.addView(if (m == "hw") buildHandwriting() else buildTyping(m))
    }

    // ------------------------------------------------------------------ handwriting panel

    private fun buildHandwriting(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val padH = if (prefs.padTall) 340f else 250f
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        val p = PadView(this) { strokes -> recognize(strokes) }.apply {
            idleMs = prefs.idleMs
            background = GradientDrawable().apply { cornerRadius = kf.px(10f).toFloat(); setColor(Color.rgb(246, 246, 248)) }
        }
        pad = p
        top.addView(p, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { setMargins(kf.px(3f), kf.px(3f), kf.px(3f), kf.px(3f)) })
        val side = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
        fun sideKey(label: String, fn: Boolean, repeat: Boolean = false, onTap: () -> Unit) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            kf.key(r, label, 1f, fn = fn, repeat = repeat, textSp = 18f, radiusDp = 14f, onTap = onTap)
            side.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, kf.px(50f)).apply { topMargin = kf.px(3f) })
        }
        sideKey("⌫", true, repeat = true) { backspace() }
        sideKey("?", false) { commit("?") }
        sideKey(",", false) { commit(",") }
        sideKey(".", false) { commit(".") }
        top.addView(side, LinearLayout.LayoutParams(kf.px(54f), ViewGroup.LayoutParams.MATCH_PARENT))
        col.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, kf.px(padH)))

        val bottom = kf.row(44f)
        kf.key(bottom, "⌨", 1.1f, fn = true, textSp = 16f) { showMode(prefs.letters) }
        kf.key(bottom, "!#1", 1.1f, fn = true, textSp = 13f) { showMode("sym") }
        kf.key(bottom, "🌐", 1.1f, fn = true, textSp = 14f, onLong = { picker() }) { toggleHwLang() }
        kf.spaceKey(bottom, spaceLabel(prefs.hwLang), 5f, 13f, onSwipe = { toggleHwLang() }) { commit(" ") }
        kf.key(bottom, if (prefs.padTall) "⤡" else "⤢", 1.1f, fn = true, textSp = 15f) {
            prefs.padTall = !prefs.padTall; showMode("hw")
        }
        // L-shaped enter: wider than a key, rising a little under the right column
        val step = kf.px(12f)
        val ent = EnterKeyView(this, step, kf.px(54f))
        kf.wire(ent, false, null) { enter() }
        bottom.clipChildren = false; col.clipChildren = false
        bottom.addView(ent, LinearLayout.LayoutParams(0, kf.px(44f) + step, 1.5f).apply { topMargin = -step })
        col.addView(bottom)
        return col
    }

    private fun recognize(strokes: List<List<P>>) {
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(40, 0)?.toString() ?: ""
        val p = pad ?: return
        val w = p.width.toFloat(); val h = p.height.toFloat()
        scope.launch {
            try {
                val lang = prefs.hwLang
                if (!InkEngine.isReady(lang)) toast(if (lang == "en") "מכין את מודל האנגלית… (בפעם הראשונה דרוש אינטרנט)" else "מכין את מודל העברית…")
                val cands: List<Cand>
                if (lang == "he") {
                    cands = Mixed.recognize(strokes, before, w, h).cands
                } else {
                    cands = InkEngine.recognize(strokes, before, w, h, lang)
                }
                val top = cands.firstOrNull()?.text ?: return@launch
                val ic2 = currentInputConnection ?: return@launch
                val prev = ic2.getTextBeforeCursor(1, 0)?.toString() ?: ""
                val hasSelection = !ic2.getSelectedText(0).isNullOrEmpty()
                val text = if (!hasSelection && prev.isNotEmpty() && !prev.last().isWhitespace()) " $top" else top
                ignoreSelUntil = SystemClock.uptimeMillis() + 400
                ic2.commitText(text, 1)
                lastInserted = text; lastCands = cands
                history.addLast(Rec(top, cands.map { it.text }, strokes, lang))
                while (history.size > 150) history.removeFirst()
                wordSugs = emptyList()
                refreshTopBar()
                if (lang == "he" && InkEngine.isReady("en") && cands.none { c -> c.text.any { it in 'A'..'Z' || it in 'a'..'z' } }) {
                    val en = try { InkEngine.recognize(strokes, "", w, h, "en").firstOrNull() } catch (_: Exception) { null }
                    if (en != null && en.text.any { it in 'A'..'Z' || it in 'a'..'z' } && lastInserted == text) {
                        lastCands = (lastCands.take(3) + en).distinctBy { it.text }
                        val rec = history.lastOrNull()
                        if (rec != null) { history.removeLast(); history.addLast(rec.copy(cands = rec.cands + en.text)) }
                        refreshTopBar()
                    }
                }
            } catch (e: Exception) {
                toast("שגיאה בזיהוי: ${e.message}")
            }
        }
    }

    private fun pickSuggestion(i: Int) {
        val c = lastCands.getOrNull(i) ?: return
        val old = lastInserted ?: return
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(old.length, 0)?.toString()
        if (before != old) return   // the text changed since; do not touch it
        val text = (if (old.startsWith(" ")) " " else "") + c.text
        ignoreSelUntil = SystemClock.uptimeMillis() + 400
        ic.beginBatchEdit(); ic.deleteSurroundingText(old.length, 0); ic.commitText(text, 1); ic.endBatchEdit()
        val rec = history.lastOrNull()
        if (rec != null && c.text != old.trim()) {
            CorrectionLog.add(this, old.trim(), c.text, "strip", rec.ink, rec.text, null, rec.lang)
            history.removeLast(); history.addLast(rec.copy(text = c.text))
        }
        lastInserted = text
        // move the chosen candidate to the front so the strip shows what is in the text
        lastCands = listOf(c) + lastCands.filterIndexed { k, _ -> k != i }
        refreshTopBar()
    }

    // ------------------------------------------------------------------ typing keyboards

    private val digits = listOf("1" to "!", "2" to "@", "3" to "#", "4" to "$", "5" to "%", "6" to "^", "7" to "&", "8" to "*", "9" to "(", "0" to ")")

    private fun buildTyping(m: String): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val h = 60f

        // number row (same in all typing modes)
        val r1 = kf.row(h)
        for ((dgt, sym) in digits) {
            val k = kf.key(r1, dgt, 1f, hint = sym, onLong = { typeChar(sym) }) { typeChar(if (shift && m != "sym") sym else dgt) }
            shiftable.add(k to dgt)
        }
        kf.key(r1, "Del", 1.3f, fn = true, textSp = 17f, repeat = true) { sendKey(KeyEvent.KEYCODE_FORWARD_DEL) }
        col.addView(r1)

        when (m) {
            "he" -> {
                val r2 = kf.row(h); kf.spacer(r2, 0.5f)
                kf.key(r2, "'", 1f, hint = "\"", onLong = { typeChar("\"") }) { typeChar("'") }
                for (c in "קראטוןםפ") letterKey(r2, c.toString())
                kf.key(r2, "⌫", 1.6f, fn = true, repeat = true, textSp = 24f) { backspace() }
                col.addView(r2)
                val r3 = kf.row(h); kf.spacer(r3, 0.25f)
                for (c in "שדגכעיחלךף") letterKey(r3, c.toString())
                kf.key(r3, "↵", 1.6f, fn = true, textSp = 24f) { enter() }
                col.addView(r3)
                val r4 = kf.row(h)
                shiftKey = kf.key(r4, "⇧", 1.5f, fn = true, textSp = 24f) { toggleShift() }
                for (c in "זסבהנמצתץ") letterKey(r4, c.toString())
                kf.key(r4, ",", 1f, hint = "!", onLong = { typeChar("!") }) { typeChar(if (shift) "!" else ",") }
                kf.key(r4, ".", 1f, hint = "?", onLong = { typeChar("?") }) { typeChar(if (shift) "?" else ".") }
                col.addView(r4)
            }
            "en" -> {
                val r2 = kf.row(h); kf.spacer(r2, 0.5f)
                for (c in "qwertyuiop") letterKey(r2, c.toString())
                kf.key(r2, "⌫", 1.6f, fn = true, repeat = true, textSp = 24f) { backspace() }
                col.addView(r2)
                val r3 = kf.row(h); kf.spacer(r3, 0.8f)
                for (c in "asdfghjkl") letterKey(r3, c.toString())
                kf.key(r3, "'", 1f, hint = "\"", onLong = { typeChar("\"") }) { typeChar("'") }
                kf.key(r3, "↵", 1.6f, fn = true, textSp = 24f) { enter() }
                col.addView(r3)
                val r4 = kf.row(h)
                shiftKey = kf.key(r4, "⇧", 1.5f, fn = true, textSp = 24f) { toggleShift() }
                for (c in "zxcvbnm") letterKey(r4, c.toString())
                kf.key(r4, ",", 1f, hint = "!", onLong = { typeChar("!") }) { typeChar(if (shift) "!" else ",") }
                kf.key(r4, ".", 1f, hint = "?", onLong = { typeChar("?") }) { typeChar(if (shift) "?" else ".") }
                kf.key(r4, "-", 1f, hint = "_", onLong = { typeChar("_") }) { typeChar("-") }
                col.addView(r4)
            }
            else -> { // symbols
                val r2 = kf.row(h); kf.spacer(r2, 0.5f)
                for (c in listOf("+", "×", "÷", "=", "/", "_", "<", ">", "[", "]")) kf.key(r2, c, 1f) { typeChar(c) }
                kf.key(r2, "⌫", 1.6f, fn = true, repeat = true, textSp = 24f) { backspace() }
                col.addView(r2)
                val r3 = kf.row(h); kf.spacer(r3, 0.25f)
                for (c in listOf("!", "@", "#", "$", "%", "^", "&", "*", "(", ")")) kf.key(r3, c, 1f) { typeChar(c) }
                kf.key(r3, "↵", 1.6f, fn = true, textSp = 24f) { enter() }
                col.addView(r3)
                val r4 = kf.row(h)
                for (c in listOf("₪", "€", "-", "'", "\"", ":", ";", ",", "?", ".", "…")) kf.key(r4, c, 1f) { typeChar(c) }
                col.addView(r4)
            }
        }

        // bottom row
        val r5 = kf.row(h)
        kf.key(r5, "✍", 1.1f, fn = true, textSp = 22f) { showMode("hw") }
        if (m == "sym") kf.key(r5, if (prefs.letters == "en") "ABC" else "אבג", 1.1f, fn = true, textSp = 17f) { showMode(prefs.letters) }
        else kf.key(r5, "!#1", 1.1f, fn = true, textSp = 18f) { showMode("sym") }
        val lang = if (m == "sym") prefs.letters else m
        kf.spaceKey(r5, spaceLabel(lang), 5f, 17f, onSwipe = { toggleTypingLang() }) { commit(" ") }
        kf.key(r5, "🌐", 1.1f, fn = true, textSp = 20f, onLong = { picker() }) { toggleTypingLang() }
        kf.key(r5, "◀", 1.1f, fn = true, textSp = 18f, repeat = true) { sendKey(KeyEvent.KEYCODE_DPAD_LEFT) }
        kf.key(r5, "▶", 1.1f, fn = true, textSp = 18f, repeat = true) { sendKey(KeyEvent.KEYCODE_DPAD_RIGHT) }
        col.addView(r5)
        return col
    }

    private fun spaceLabel(lang: String) = if (lang == "en") "‹  English  ›" else "‹  עברית  ›"

    /** handwriting: switch the recognition language */
    private fun toggleHwLang() {
        prefs.hwLang = if (prefs.hwLang == "he") "en" else "he"
        showMode("hw")
        val lang = prefs.hwLang
        scope.launch { try { InkEngine.ensure(lang) } catch (e: Exception) { toast("הורדת המודל נכשלה: ${e.message}") } }
    }

    /** typing: switch between the Hebrew and English keyboards */
    private fun toggleTypingLang() {
        val cur = if (mode == "sym") prefs.letters else mode
        showMode(if (cur == "he") "en" else "he")
    }

    private fun letterKey(row: LinearLayout, c: String) {
        val k = kf.key(row, c, 1f) { typeChar(if (shift && mode == "en") c.uppercase() else c) }
        if (mode == "en") shiftable.add(k to c)
    }

    private fun toggleShift() {
        val now = SystemClock.uptimeMillis()
        if (shift && !capsLock && now - lastShiftTap < 350) capsLock = true      // double tap = caps lock
        else { shift = !shift; capsLock = false }
        lastShiftTap = now
        updateShiftLabels()
    }

    private fun updateShiftLabels() {
        shiftKey?.setLabel(if (capsLock) "⇪" else "⇧")
        shiftKey?.main?.setTextColor(if (shift) KeyColors.ACCENT else KeyColors.TEXT)
        for ((k, base) in shiftable) {
            if (base.length == 1 && base[0].isLetter()) k.setLabel(if (shift) base.uppercase() else base)
        }
    }

    private fun typeChar(s: String) {
        commit(s)
        if (shift && !capsLock) { shift = false; updateShiftLabels() }
    }

    // ------------------------------------------------------------------ editing actions

    private fun commit(s: String) {
        currentInputConnection?.commitText(s, 1)
        clearSuggestions()
    }

    private fun clearSuggestions() {
        if (lastCands.isNotEmpty() || lastInserted != null) { lastInserted = null; lastCands = emptyList(); refreshTopBar() }
    }

    private fun sendKey(code: Int) { sendDownUpKeyEvents(code); clearSuggestions() }

    private fun backspace() {
        val p = pad
        if (p != null && !p.isEmpty) { p.undo(); return }
        val ic = currentInputConnection
        val sel = ic?.getSelectedText(0)
        if (sel.isNullOrEmpty()) sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL) else ic?.commitText("", 1)
        clearSuggestions()
    }

    private fun enter() {
        val info = currentInputEditorInfo
        val opts = info?.imeOptions ?: 0
        val action = opts and EditorInfo.IME_MASK_ACTION
        val noEnterAction = (opts and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        val multiLine = ((info?.inputType ?: 0) and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
        if (!multiLine && !noEnterAction && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            currentInputConnection?.performEditorAction(action)
        } else {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
        clearSuggestions()
    }

    private fun switchKeyboard() {
        val switched = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) switchToPreviousInputMethod() else false
        if (!switched) picker()
    }

    private fun picker() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
