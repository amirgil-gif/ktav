package com.amirgil.ktav

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/** Setup screen: enable the keyboard, download the Hebrew model, open the lab. */
class MainActivity : AppCompatActivity() {
    private lateinit var modelStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        fun text(s: String, size: Float = 16f) = TextView(this).apply {
            this.text = s; textSize = size; setPadding(0, pad / 2, 0, pad / 2)
        }.also { col.addView(it) }
        fun button(s: String, onClick: () -> Unit) = Button(this).apply {
            this.text = s; setOnClickListener { onClick() }
        }.also { col.addView(it) }

        val version = packageManager.getPackageInfo(packageName, 0).versionName
        text("כתב – מקלדת כתב יד", 22f)
        text("גרסה $version", 13f)
        text("1. מפעילים את המקלדת בהגדרות ומאשרים את האזהרה (אנדרואיד מציג אותה לכל מקלדת).")
        button("פתח הגדרות מקלדות") { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        text("2. בוחרים את \"כתב\" כמקלדת הפעילה.")
        button("בחר מקלדת") {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
        }
        text("3. מורידים פעם אחת את מודל העברית של גוגל (בערך 20MB). אחרי זה הזיהוי עובד בלי אינטרנט, והכתב לא נשלח לשום מקום.")
        modelStatus = text("בודק מודל…")
        button("הורד מודל עברית") { downloadModel() }
        val prefs = Prefs(this)
        text("הגדרות", 20f)
        col.addView(CheckBox(this).apply {
            text = "רטט קל בלחיצה על מקש"; textSize = 16f; isChecked = prefs.haptics
            setOnCheckedChangeListener { _, v -> prefs.haptics = v }
        })
        text("כמה זמן לחכות אחרי שמפסיקים לכתוב, לפני שהכתב הופך לטקסט:")
        val opts = listOf(600L to "קצר (0.6 שנ')", 900L to "רגיל (0.9 שנ')", 1300L to "ארוך (1.3 שנ')", 1800L to "ארוך מאוד (1.8 שנ')")
        col.addView(RadioGroup(this).apply {
            for ((ms, label) in opts) addView(RadioButton(this@MainActivity).apply {
                text = label; textSize = 16f; id = View.generateViewId()
                isChecked = prefs.idleMs == ms
                setOnClickListener { prefs.idleMs = ms }
            })
        })
        text("גודל הטקסט של התאריך (כפתורי 📅):")
        col.addView(android.widget.EditText(this).apply {
            setText(prefs.dateSize.toString()); inputType = android.text.InputType.TYPE_CLASS_NUMBER
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) { s?.toString()?.toIntOrNull()?.let { if (it in 6..60) prefs.dateSize = it } }
            })
        })
        text("תיקונים", 20f)
        text("כל מילה שתיקנת (בהקשה על מילה או בבחירת הצעה) נשמרת במכשיר כדוגמה ללמידה. שום דבר לא נשלח בלי שתייצא.")
        val corrInfo = text("")
        fun refreshCorr() { corrInfo.text = "נשמרו ${CorrectionLog.count(this)} תיקונים" }
        refreshCorr()
        button("שתף קובץ תיקונים") {
            val f = CorrectionLog.exportCopy(this)
            if (f == null) { corrInfo.text = "עוד אין תיקונים"; return@button }
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "com.amirgil.ktav.files", f)
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, "שתף תיקונים"))
        }
        var clearArmed = 0L
        button("מחק תיקונים") {
            if (System.currentTimeMillis() - clearArmed > 3000) { clearArmed = System.currentTimeMillis(); corrInfo.text = "לחץ שוב כדי למחוק"; return@button }
            CorrectionLog.clear(this); refreshCorr()
        }
        text("מעבדה: מריצה את המשפטים שכתבת בדף האיסוף דרך המנוע, ומודדת דיוק.")
        button("פתח מעבדה") { startActivity(Intent(this, LabActivity::class.java)) }

        setContentView(ScrollView(this).apply { addView(col) })
        refreshModel()
    }

    private fun refreshModel() {
        lifecycleScope.launch {
            modelStatus.text = try {
                if (InkEngine.isDownloaded()) "מודל עברית: מותקן ✓" else "מודל עברית: עוד לא הורד"
            } catch (e: Exception) {
                "שגיאה בבדיקת המודל: ${e.message}"
            }
        }
    }

    private fun downloadModel() {
        modelStatus.text = "מוריד…"
        lifecycleScope.launch {
            modelStatus.text = try {
                InkEngine.ensure(); "מודל עברית: מותקן ✓"
            } catch (e: Exception) {
                "ההורדה נכשלה: ${e.message}"
            }
        }
    }
}
