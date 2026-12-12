package com.amirgil.ktav

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.vision.digitalink.DigitalInkRecognition
import com.google.mlkit.vision.digitalink.DigitalInkRecognitionModel
import com.google.mlkit.vision.digitalink.DigitalInkRecognitionModelIdentifier
import com.google.mlkit.vision.digitalink.DigitalInkRecognizer
import com.google.mlkit.vision.digitalink.DigitalInkRecognizerOptions
import com.google.mlkit.vision.digitalink.Ink
import com.google.mlkit.vision.digitalink.RecognitionContext
import com.google.mlkit.vision.digitalink.WritingArea
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await

/** One point of ink: position in pixels, time in milliseconds. */
data class P(val x: Float, val y: Float, val t: Long)

/** One candidate text from the recogniser (score may be null for some models). */
data class Cand(val text: String, val score: Float?)

/**
 * Wrapper around ML Kit Digital Ink. One model per language ("he", "en");
 * each is downloaded once, then recognition works offline.
 */
object InkEngine {
    private val models = HashMap<String, DigitalInkRecognitionModel>()
    private val recognizers = HashMap<String, DigitalInkRecognizer>()
    private val lock = Mutex()

    private fun model(lang: String): DigitalInkRecognitionModel = models.getOrPut(lang) {
        val id = DigitalInkRecognitionModelIdentifier.fromLanguageTag(lang)
            ?: throw IllegalStateException("ML Kit has no handwriting model for $lang")
        DigitalInkRecognitionModel.builder(id).build()
    }

    /** true once the Hebrew recogniser is open (the default language) */
    val ready: Boolean get() = recognizers.containsKey("he")

    fun isReady(lang: String) = recognizers.containsKey(lang)

    suspend fun isDownloaded(lang: String = "he"): Boolean =
        RemoteModelManager.getInstance().isModelDownloaded(model(lang)).await()

    /** Downloads the model for [lang] if needed and opens its recogniser. */
    suspend fun ensure(lang: String = "he") {
        if (recognizers.containsKey(lang)) return
        lock.withLock {
            if (recognizers.containsKey(lang)) return
            val m = model(lang)
            val mgr = RemoteModelManager.getInstance()
            if (!mgr.isModelDownloaded(m).await()) mgr.download(m, DownloadConditions.Builder().build()).await()
            recognizers[lang] = DigitalInkRecognition.getClient(DigitalInkRecognizerOptions.builder(m).build())
        }
    }

    /**
     * Recognises the given strokes.
     * @param pre text that comes before this ink (helps the language model), may be empty
     * @param w,h size of the writing area in the same units as the points
     */
    suspend fun recognize(strokes: List<List<P>>, pre: String, w: Float, h: Float, lang: String = "he"): List<Cand> {
        ensure(lang)
        val ib = Ink.builder()
        for (s in strokes) {
            if (s.isEmpty()) continue
            val sb = Ink.Stroke.builder()
            for (p in s) sb.addPoint(Ink.Point.create(p.x, p.y, p.t))
            ib.addStroke(sb.build())
        }
        val ctx = RecognitionContext.builder()
            .setPreContext(pre.takeLast(20))
            .setWritingArea(WritingArea(w, h))
            .build()
        val res = recognizers.getValue(lang).recognize(ib.build(), ctx).await()
        return res.candidates.map { Cand(it.text, it.score) }
    }
}
