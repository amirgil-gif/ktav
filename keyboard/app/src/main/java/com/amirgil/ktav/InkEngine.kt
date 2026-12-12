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

/** Wrapper around ML Kit Digital Ink for Hebrew. The model is downloaded once, then works offline. */
object InkEngine {
    private val model: DigitalInkRecognitionModel by lazy {
        val id = DigitalInkRecognitionModelIdentifier.fromLanguageTag("he")
            ?: throw IllegalStateException("ML Kit has no Hebrew handwriting model")
        DigitalInkRecognitionModel.builder(id).build()
    }
    private var recognizer: DigitalInkRecognizer? = null
    private val lock = Mutex()

    @Volatile
    var ready = false
        private set

    suspend fun isDownloaded(): Boolean =
        RemoteModelManager.getInstance().isModelDownloaded(model).await()

    /** Downloads the Hebrew model if needed and opens the recogniser. */
    suspend fun ensure() {
        if (ready) return
        lock.withLock {
            if (ready) return
            val mgr = RemoteModelManager.getInstance()
            if (!mgr.isModelDownloaded(model).await()) {
                mgr.download(model, DownloadConditions.Builder().build()).await()
            }
            if (recognizer == null) {
                recognizer = DigitalInkRecognition.getClient(
                    DigitalInkRecognizerOptions.builder(model).build()
                )
            }
            ready = true
        }
    }

    /**
     * Recognises the given strokes.
     * @param pre text that comes before this ink (helps the language model), may be empty
     * @param w,h size of the writing area in the same units as the points
     */
    suspend fun recognize(strokes: List<List<P>>, pre: String, w: Float, h: Float): List<Cand> {
        ensure()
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
        val res = recognizer!!.recognize(ib.build(), ctx).await()
        return res.candidates.map { Cand(it.text, it.score) }
    }
}
