package com.amirgil.ktav

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Every correction is saved on the device as one JSON line: the word before and after,
 * where the suggestion came from, and the handwriting (ink) when it is known.
 * These are training examples for the personal model. Nothing is sent anywhere;
 * the file leaves the device only if the person exports it from the app.
 */
object CorrectionLog {
    private fun file(ctx: Context) = File(ctx.filesDir, "corrections.jsonl")

    fun add(
        ctx: Context, from: String, to: String, source: String,
        ink: List<List<P>>? = null, recText: String? = null, recIndex: Int? = null, lang: String = "he"
    ) {
        try {
            val o = JSONObject().apply {
                put("t", System.currentTimeMillis()); put("from", from); put("to", to)
                put("source", source); put("lang", lang)
                if (recText != null) put("recText", recText)
                if (recIndex != null) put("recIndex", recIndex)
                if (ink != null) put("ink", JSONArray(ink.map { s ->
                    JSONArray(s.map { p -> JSONArray(listOf(Math.round(p.x * 10) / 10.0, Math.round(p.y * 10) / 10.0, p.t)) })
                }))
            }
            file(ctx).appendText(o.toString() + "\n")
        } catch (_: Exception) { }
    }

    fun count(ctx: Context): Int = try { file(ctx).takeIf { it.exists() }?.useLines { it.count() } ?: 0 } catch (_: Exception) { 0 }

    /** copies the log to a shareable file in the cache folder */
    fun exportCopy(ctx: Context): File? {
        val f = file(ctx); if (!f.exists()) return null
        val dir = File(ctx.cacheDir, "exports").apply { mkdirs() }
        return File(dir, "ktav-corrections.txt").also { f.copyTo(it, overwrite = true) }
    }

    fun clear(ctx: Context) { file(ctx).delete() }
}
