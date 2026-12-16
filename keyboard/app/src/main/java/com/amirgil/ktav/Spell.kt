package com.amirgil.ktav

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Hebrew word list (most frequent first) used to suggest corrections for a word:
 * words one edit away (a letter swapped, missing, extra or two letters transposed),
 * ranked by how common they are. Final letters (ך ם ן ף ץ) are fixed by position.
 */
object Spell {
    private const val LETTERS = "אבגדהוזחטיכלמנסעפצקרשת"
    private val TO_FINAL = mapOf('כ' to 'ך', 'מ' to 'ם', 'נ' to 'ן', 'פ' to 'ף', 'צ' to 'ץ')
    private val TO_PLAIN = TO_FINAL.entries.associate { (k, v) -> v to k }

    @Volatile
    private var rank: HashMap<String, Int>? = null
    @Volatile
    private var english: HashSet<String>? = null

    fun isKnown(w: String): Boolean = rank?.containsKey(w) == true
    fun isEnglishWord(w: String): Boolean = english?.contains(w.lowercase()) == true

    suspend fun load(ctx: Context) {
        if (rank != null) return
        withContext(Dispatchers.IO) {
            val m = HashMap<String, Int>(100_000)
            ctx.assets.open("he_words.txt").bufferedReader(Charsets.UTF_8).useLines { seq ->
                var i = 0
                seq.forEach { w -> if (w.isNotBlank() && !m.containsKey(w)) m[w] = i++ }
            }
            rank = m
            val e = HashSet<String>(70_000)
            ctx.assets.open("en_words.txt").bufferedReader(Charsets.UTF_8).useLines { seq -> seq.forEach { if (it.isNotBlank()) e.add(it) } }
            english = e
        }
    }

    fun isHebrewWord(w: String) = w.isNotEmpty() && w.all { it in 'א'..'ת' }

    /** puts final letters only at the end of the word */
    fun fixFinals(w: String): String = buildString {
        for ((i, c) in w.withIndex()) {
            val plain = TO_PLAIN[c] ?: c
            append(if (i == w.length - 1) TO_FINAL[plain] ?: plain else plain)
        }
    }

    fun edits1(w: String): Set<String> {
        val out = HashSet<String>()
        for (i in w.indices) out.add(w.removeRange(i, i + 1))                                   // delete
        for (i in 0 until w.length - 1) out.add(w.substring(0, i) + w[i + 1] + w[i] + w.substring(i + 2)) // transpose
        for (i in w.indices) for (c in LETTERS) out.add(w.substring(0, i) + c + w.substring(i + 1))      // replace
        for (i in 0..w.length) for (c in LETTERS) out.add(w.substring(0, i) + c + w.substring(i))        // insert
        return out.mapTo(HashSet()) { fixFinals(it) }
    }

    /** suggestions for [w], most common first; empty if the list is not loaded or the word is not Hebrew */
    fun suggest(w: String, limit: Int = 4, ranks: Map<String, Int>? = rank): List<String> {
        val r = ranks ?: return emptyList()
        if (!isHebrewWord(w) || w.length < 2) return emptyList()
        val out = mutableListOf<String>()
        val fixed = fixFinals(w)
        if (fixed != w && r.containsKey(fixed)) out.add(fixed)
        edits1(w).filter { it != w && it != fixed && it.length >= 2 && r.containsKey(it) }
            .sortedBy { r[it] }
            .forEach { if (out.size < limit) out.add(it) }
        return out
    }
}
