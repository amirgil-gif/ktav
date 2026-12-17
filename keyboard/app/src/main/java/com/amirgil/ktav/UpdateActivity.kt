package com.amirgil.ktav

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipFile

/**
 * Checks GitHub for a newer build of the keyboard, downloads it (verifying it is complete)
 * and opens Android's installer. The person confirms every step on screen.
 */
class UpdateActivity : AppCompatActivity() {
    private val base = "https://github.com/amirgil-gif/ktav/releases/download/keyboard-latest/"
    private lateinit var status: TextView
    private lateinit var bar: ProgressBar
    private lateinit var action: Button
    private var latest = 0L
    private var expectedSize = -1L
    private var apk: File? = null
    private var waitingForPermission = false

    private val installed: Long
        get() {
            val pi = packageManager.getPackageInfo(packageName, 0)
            return if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        status = TextView(this).apply { textSize = 17f; text = "בודק אם יש גרסה חדשה…" }
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; visibility = View.GONE }
        action = Button(this).apply { visibility = View.GONE }
        val close = Button(this).apply { text = "סגור"; setOnClickListener { finish() } }
        col.addView(status); col.addView(bar); col.addView(action); col.addView(close)
        setContentView(col)
        check()
    }

    override fun onResume() {
        super.onResume()
        // back from the "install unknown apps" setting
        if (waitingForPermission) { waitingForPermission = false; install() }
    }

    private fun check() {
        lifecycleScope.launch {
            try {
                val v = withContext(Dispatchers.IO) { get(base + "version.txt").trim() }
                val parts = v.split(Regex("\\s+"))
                latest = parts[0].toLong(); expectedSize = parts.getOrNull(1)?.toLongOrNull() ?: -1L
                if (latest <= installed) {
                    status.text = "יש לך את הגרסה האחרונה (בנייה $installed)."
                } else {
                    status.text = "יש גרסה חדשה: בנייה $latest (מותקנת: $installed).\nגודל: ${if (expectedSize > 0) "%.1f MB".format(expectedSize / 1e6) else "לא ידוע"}"
                    action.text = "הורד והתקן"; action.visibility = View.VISIBLE
                    action.setOnClickListener { download() }
                }
            } catch (e: Exception) {
                status.text = "לא הצלחתי לבדוק עדכונים: ${e.message}\nבדוק חיבור לאינטרנט."
            }
        }
    }

    private fun download() {
        action.isEnabled = false; bar.visibility = View.VISIBLE; bar.progress = 0
        status.text = "מוריד…"
        lifecycleScope.launch {
            try {
                val f = withContext(Dispatchers.IO) {
                    val dir = File(cacheDir, "updates").apply { mkdirs() }
                    dir.listFiles()?.forEach { it.delete() }
                    val out = File(dir, "ktav-keyboard-$latest.apk")
                    val c = open(base + "ktav-keyboard.apk")
                    val total = c.contentLengthLong
                    c.inputStream.use { inp ->
                        out.outputStream().use { o ->
                            val buf = ByteArray(64 * 1024); var done = 0L
                            while (true) {
                                val n = inp.read(buf); if (n < 0) break
                                o.write(buf, 0, n); done += n
                                if (total > 0) { val pct = (done * 100 / total).toInt(); withContext(Dispatchers.Main) { bar.progress = pct } }
                            }
                        }
                    }
                    // make sure the file is complete and readable before offering it to the installer
                    if (total > 0 && out.length() != total) throw IllegalStateException("ההורדה לא הושלמה")
                    if (expectedSize > 0 && out.length() != expectedSize) throw IllegalStateException("הקובץ עדיין מתעדכן ב-GitHub, נסה שוב בעוד דקה")
                    ZipFile(out).use { z -> if (z.getEntry("AndroidManifest.xml") == null) throw IllegalStateException("הקובץ פגום") }
                    out
                }
                apk = f
                status.text = "ההורדה הושלמה. פותח את ההתקנה…"
                install()
            } catch (e: Exception) {
                status.text = "ההורדה נכשלה: ${e.message}"
                action.isEnabled = true; action.text = "נסה שוב"
            }
        }
    }

    private fun install() {
        val f = apk ?: return
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            status.text = "אנדרואיד מבקש לאשר ל\"כתב\" להתקין עדכונים. הפעל את האפשרות במסך שנפתח וחזור לכאן."
            waitingForPermission = true
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        val uri = FileProvider.getUriForFile(this, "com.amirgil.ktav.files", f)
        startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        })
        status.text = "אשר את ההתקנה במסך של אנדרואיד. המקלדת תתעדכן ותיפתח מחדש."
    }

    private fun open(url: String): HttpURLConnection {
        var u = URL(url)
        repeat(5) {
            val c = (u.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false; connectTimeout = 15000; readTimeout = 30000
                setRequestProperty("Cache-Control", "no-cache")
            }
            val code = c.responseCode
            if (code in 300..399) { u = URL(u, c.getHeaderField("Location")); c.disconnect(); return@repeat }
            if (code != 200) throw IllegalStateException("שגיאת שרת $code")
            return c
        }
        throw IllegalStateException("יותר מדי הפניות")
    }

    private fun get(url: String): String = open(url).inputStream.bufferedReader().use { it.readText() }
}
