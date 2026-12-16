package com.amirgil.ktav

/**
 * Hebrew handwriting with English inside it (e.g. "אובחן עם OCD").
 * The strokes are split into Hebrew and English runs by writing direction; each run is read
 * by its own model and the results are joined in writing order. When nothing is written left
 * to right, this is exactly the plain Hebrew recognition (no extra cost).
 */
object Mixed {
    data class Result(val text: String, val cands: List<Cand>, val usedEnglish: Boolean)

    private fun hasLatin(s: String) = s.any { it in 'a'..'z' || it in 'A'..'Z' }
    private fun core(w: String) = w.trim().trim { TextUtil.PUNCT.indexOf(it) >= 0 }
    private fun acronym(w: String) = Regex("^[A-Z][A-Z0-9]{1,5}$").matches(core(w))

    suspend fun recognize(strokes: List<List<P>>, pre: String, w: Float, h: Float): Result {
        val he = InkEngine.recognize(strokes, pre, w, h, "he")
        val heTop = he.firstOrNull()?.text ?: return Result("", he, false)
        if (!InkEngine.isReady("en")) return Result(heTop, he, false)
        val runs = TextUtil.scriptRuns(strokes)
        if (runs.none { it.first }) return Result(heTop, he, false)

        // read each run with its own model
        val parts = mutableListOf<String>()
        var used = false
        var ctx = pre
        for ((isEn, idx) in runs) {
            val rs = idx.map { strokes[it] }
            var text: String
            if (isEn) {
                val en = InkEngine.recognize(rs, "", w, h, "en").firstOrNull()?.text?.trim().orEmpty()
                if (hasLatin(en)) {
                    // extra safety: if Hebrew reads this run as real Hebrew words and English is not an acronym, keep Hebrew
                    val heRun = InkEngine.recognize(rs, ctx, w, h, "he").firstOrNull()?.text?.trim().orEmpty()
                    val heIsWords = heRun.isNotEmpty() && heRun.split(' ').all { Spell.isKnown(core(it)) || core(it).isEmpty() }
                    val enIsWords = acronym(en) || en.split(' ').all { core(it).isEmpty() || acronym(it) || Spell.isEnglishWord(core(it)) }
                    if (heIsWords && !enIsWords) text = heRun
                    else { text = en; used = true }
                } else {
                    // numbers and punctuation: the Hebrew model already reads them well
                    text = InkEngine.recognize(rs, ctx, w, h, "he").firstOrNull()?.text?.trim().orEmpty()
                }
            } else {
                text = InkEngine.recognize(rs, ctx, w, h, "he").firstOrNull()?.text?.trim().orEmpty()
            }
            if (text.isNotEmpty()) { parts.add(text); ctx = (ctx + " " + text).takeLast(20) }
        }
        if (!used) return Result(heTop, he, false)
        val mixed = parts.joinToString(" ")
        val cands = (listOf(Cand(mixed, null)) + he).distinctBy { it.text }
        return Result(mixed, cands, true)
    }
}
