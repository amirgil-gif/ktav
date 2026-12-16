package com.amirgil.ktav

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lab: imports the file exported from the collection page, runs every sentence through
 * ML Kit (row by row), shows accuracy and exports the candidates so they can be analysed.
 * Nothing leaves the device unless the person shares the results file.
 */
class LabActivity : AppCompatActivity() {
    private data class Line(
        val id: String, val text: String, val input: String,
        val strokes: List<List<P>>, val padW: Float, val padH: Float
    )

    private lateinit var status: TextView
    private lateinit var results: TextView
    private lateinit var runBtn: Button
    private lateinit var shareBtn: Button
    private var lines: List<Line> = emptyList()
    private var exportFile: File? = null

    private val pick = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) load(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        col.addView(TextView(this).apply {
            text = "בוחרים את קובץ הייצוא מדף האיסוף (ktav-….txt או .json), ומריצים."
            textSize = 16f
        })
        col.addView(Button(this).apply { text = "בחר קובץ"; setOnClickListener { pick.launch(arrayOf("*/*")) } })
        runBtn = Button(this).apply { text = "הרץ"; isEnabled = false; setOnClickListener { run() } }
        col.addView(runBtn)
        status = TextView(this).apply { textSize = 15f; setPadding(0, pad / 2, 0, pad / 2) }
        col.addView(status)
        results = TextView(this).apply { textSize = 15f; setTextIsSelectable(true) }
        col.addView(results)
        shareBtn = Button(this).apply { text = "שתף קובץ תוצאות"; isEnabled = false; setOnClickListener { share() } }
        col.addView(shareBtn)
        setContentView(ScrollView(this).apply { addView(col) })
    }

    private fun load(uri: Uri) {
        lifecycleScope.launch {
            try {
                val txt = withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)!!.bufferedReader(Charsets.UTF_8).use { it.readText() }
                }
                lines = withContext(Dispatchers.Default) { parse(txt) }
                status.text = "נטענו ${lines.size} משפטים."
                runBtn.isEnabled = lines.isNotEmpty()
            } catch (e: Exception) {
                status.text = "שגיאה בקריאת הקובץ: ${e.message}"
            }
        }
    }

    private fun parse(txt: String): List<Line> {
        val arr = JSONObject(txt).getJSONArray("lines")
        val out = mutableListOf<Line>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val sa = o.getJSONArray("strokes")
            val strokes = (0 until sa.length()).map { si ->
                val pa = sa.getJSONArray(si)
                (0 until pa.length()).map { pi ->
                    val p = pa.getJSONObject(pi)
                    P(p.getDouble("x").toFloat(), p.getDouble("y").toFloat(), p.getLong("t"))
                }
            }.filter { it.isNotEmpty() }
            val meta = o.optJSONObject("meta")
            out.add(
                Line(
                    o.getString("id"), o.getString("text"), o.optString("input", "pen"), strokes,
                    meta?.optDouble("padW", 600.0)?.toFloat() ?: 600f,
                    meta?.optDouble("padH", 300.0)?.toFloat() ?: 300f
                )
            )
        }
        return out.sortedBy { it.id }
    }

    private fun run() {
        runBtn.isEnabled = false; shareBtn.isEnabled = false
        lifecycleScope.launch {
            try {
                status.text = "מכין את מודל העברית…"
                InkEngine.ensure()
                try { InkEngine.ensure("en") } catch (_: Exception) { }
                Spell.load(this@LabActivity)
                var em = 0; var wcm = 0                                // with English detection (mixed)
                val outLines = JSONArray()
                var e = 0; var n = 0; var wc = 0; var wt = 0          // all lines
                var eh = 0; var nh = 0; var wch = 0; var wth = 0      // Hebrew-only lines
                var e1 = 0; var n1 = 0; var eo = 0                    // one-row lines: top-1 vs best candidate
                for ((k, line) in lines.withIndex()) {
                    status.text = "מזהה ${k + 1}/${lines.size}…"
                    val rows = TextUtil.splitRows(line.strokes)
                    val rowsJson = JSONArray()
                    val hypParts = mutableListOf<String>()
                    val mixParts = mutableListOf<String>()
                    var bestOneRow: String? = null
                    for (row in rows) {
                        val rs = row.map { line.strokes[it] }
                        val cands = InkEngine.recognize(rs, hypParts.joinToString(" "), line.padW, line.padH)
                        val top = cands.firstOrNull()?.text ?: ""
                        hypParts.add(top)
                        mixParts.add(Mixed.recognize(rs, mixParts.joinToString(" "), line.padW, line.padH).text)
                        if (rows.size == 1) {
                            val ref = TextUtil.lettersOf(line.text)
                            bestOneRow = cands.minByOrNull { TextUtil.edit(TextUtil.lettersOf(it.text), ref) }?.text
                        }
                        rowsJson.put(JSONObject().apply {
                            put("strokes", JSONArray(row))
                            put("cands", JSONArray(cands.map { c ->
                                JSONObject().apply { put("t", c.text); if (c.score != null) put("s", c.score.toDouble()) }
                            }))
                        })
                    }
                    val hyp = hypParts.joinToString(" ")
                    val ref = TextUtil.lettersOf(line.text)
                    val ed = TextUtil.edit(TextUtil.lettersOf(hyp), ref)
                    val hypW = hyp.split(Regex("\\s+")).map { TextUtil.stripPunct(it) }.toSet()
                    val refW = line.text.split(Regex("\\s+")).map { TextUtil.stripPunct(it) }.filter { it.isNotEmpty() }
                    val good = refW.count { it in hypW }
                    e += ed; n += ref.length; wc += good; wt += refW.size
                    val mix = mixParts.joinToString(" ")
                    em += TextUtil.edit(TextUtil.lettersOf(mix), ref)
                    val mixW = mix.split(Regex("\\s+")).map { TextUtil.stripPunct(it) }.toSet()
                    wcm += refW.count { it in mixW }
                    if (TextUtil.isHebrewOnlyLine(line.text)) { eh += ed; nh += ref.length; wch += good; wth += refW.size }
                    if (rows.size == 1 && bestOneRow != null) {
                        e1 += ed; n1 += ref.length; eo += TextUtil.edit(TextUtil.lettersOf(bestOneRow), ref)
                    }
                    outLines.put(JSONObject().apply {
                        put("id", line.id); put("text", line.text); put("input", line.input)
                        put("hyp", hyp); put("hypMixed", mix); put("rows", rowsJson)
                    })
                }
                fun pct(a: Int, b: Int) = if (b == 0) "—" else String.format(Locale.US, "%.1f%%", 100.0 * a / b)
                results.text = buildString {
                    appendLine("ML Kit לבד (בלי המודל האישי):")
                    appendLine("• כל המשפטים: אותיות ${pct(n - e, n)} · מילים ${pct(wc, wt)}")
                    appendLine("• משפטים בעברית בלבד: אותיות ${pct(nh - eh, nh)} · מילים ${pct(wch, wth)}")
                    appendLine("• עם זיהוי אנגלית בתוך עברית: אותיות ${pct(n - em, n)} · מילים ${pct(wcm, wt)}")
                    appendLine("• משפטים בשורה אחת: ההצעה הראשונה ${pct(n1 - e1, n1)} · הטובה מבין ההצעות ${pct(n1 - eo, n1)}")
                    appendLine()
                    appendLine("(מילה נחשבת נכונה גם אם פיסוק לידה לא זוהה)")
                }
                val root = JSONObject().apply {
                    put("app", "ktav-lab"); put("engine", "mlkit-digital-ink-he")
                    put("created", System.currentTimeMillis()); put("lines", outLines)
                }
                val dir = File(cacheDir, "exports").apply { mkdirs() }
                val stamp = SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(Date())
                exportFile = File(dir, "ktav-lab-$stamp.txt").apply { writeText(root.toString()) }
                status.text = "הסתיים: ${lines.size} משפטים."
                shareBtn.isEnabled = true
            } catch (e: Exception) {
                status.text = "שגיאה: ${e.message}"
            } finally {
                runBtn.isEnabled = true
            }
        }
    }

    private fun share() {
        val f = exportFile ?: return
        val uri = FileProvider.getUriForFile(this, "com.amirgil.ktav.files", f)
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "שתף תוצאות"))
    }
}
