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

    /**
     * Splits strokes (in writing order) into runs of Hebrew and English.
     * English (and numbers) are written left to right, Hebrew right to left, so a run of
     * at least 3 strokes that keeps advancing to the right is marked as English.
     * Tested on the collected sentences: no Hebrew sentence without digits was flagged.
     */
    fun scriptRuns(strokes: List<List<P>>): List<Pair<Boolean, List<Int>>> {
        val n = strokes.size
        if (n == 0) return emptyList()
        val minX = strokes.map { s -> s.minOf { it.x } }; val maxX = strokes.map { s -> s.maxOf { it.x } }
        val minY = strokes.map { s -> s.minOf { it.y } }; val maxY = strokes.map { s -> s.maxOf { it.y } }
        val hs = (0 until n).map { maxY[it] - minY[it] }.filter { it > 2f }.sorted()
        val h = if (hs.isEmpty()) 20f else maxOf(8f, hs[hs.size / 2])
        val cx = (0 until n).map { (minX[it] + maxX[it]) / 2f }
        val cy = (0 until n).map { (minY[it] + maxY[it]) / 2f }
        val eng = BooleanArray(n)
        var i = 0
        while (i < n - 1) {
            val dx = (cx[i + 1] - cx[i]) / h
            if (dx > 0.15f && kotlin.math.abs(cy[i + 1] - cy[i]) < 1.6f * h) {
                var j = i; var rs = 0; var nz = 0
                while (j < n - 1) {
                    val d = (cx[j + 1] - cx[j]) / h
                    if (d < -0.6f || kotlin.math.abs(cy[j + 1] - cy[j]) >= 1.6f * h) break
                    if (d > 0.15f) rs++
                    if (kotlin.math.abs(d) > 0.15f) nz++
                    j++
                }
                val net = (cx[j] - cx[i]) / h
                if (j - i >= 2 && rs >= 2 && rs.toFloat() / nz >= 0.6f && net > 0.8f) {
                    for (k in i..j) eng[k] = true
                    i = j + 1; continue
                }
            }
            i++
        }
        val runs = mutableListOf<Pair<Boolean, MutableList<Int>>>()
        for (k in 0 until n) {
            if (runs.isNotEmpty() && runs.last().first == eng[k]) runs.last().second.add(k)
            else runs.add(eng[k] to mutableListOf(k))
        }
        return runs
    }
}
