package com.amirgil.ktav

/** Small helpers shared by the lab and the keyboard. */
object TextUtil {
    const val PUNCT = ".,?!:;-\"'()/"

    fun lettersOf(s: String): String = s.filterNot { it.isWhitespace() }

    fun stripPunct(w: String): String = w.filterNot { PUNCT.indexOf(it) >= 0 }

    fun isHebrewOnlyLine(text: String): Boolean =
        text.any { it in 'א'..'ת' } && text.none { it in 'a'..'z' || it in 'A'..'Z' }

    fun edit(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val tmp = dp[j]
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return dp[b.length]
    }

    /**
     * Splits strokes into rows (lines of writing) by the vertical centre of each stroke.
     * Returns rows top-to-bottom; each row keeps the original writing order.
     */
    fun splitRows(strokes: List<List<P>>): List<List<Int>> {
        if (strokes.isEmpty()) return emptyList()
        val cy = strokes.map { s -> (s.minOf { it.y } + s.maxOf { it.y }) / 2f }
        val hs = strokes.map { s -> s.maxOf { it.y } - s.minOf { it.y } }.filter { it > 2f }.sorted()
        val h = if (hs.isEmpty()) 20f else maxOf(8f, hs[hs.size / 2])
        val order = cy.indices.sortedBy { cy[it] }
        val rows = mutableListOf(mutableListOf(order[0]))
        for (k in 1 until order.size) {
            if (cy[order[k]] - cy[order[k - 1]] > 1.6f * h) rows.add(mutableListOf(order[k]))
            else rows.last().add(order[k])
        }
        return rows.map { it.sorted() }
    }
}
