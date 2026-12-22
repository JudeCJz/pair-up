package com.pcremote.app.data

/** Search that forgives typing mistakes. Lower is better, null = no match. */
object Fuzzy {
  /** From here on a match is only similar, not literal. */
  const val SIMILAR = 10

  /**
   * 0 the same, 1 starts with it, 2 a word starts with it, 3 its initials, 4 contains it, 5 contains
   * all words; [SIMILAR] and up: words with a typo or two, or letters left out.
   */
  fun score(query: String, text: String): Int? {
    val q = query.trim().lowercase()
    val t = text.lowercase()
    if (q.isEmpty()) return 0
    val words = t.split(SEPARATORS).filter { it.isNotEmpty() }
    val parts = q.split(SEPARATORS).filter { it.isNotEmpty() }
    return when {
      t == q -> 0
      t.startsWith(q) -> 1
      words.any { it.startsWith(q) } -> 2
      q.length in 2..4 && words.size > 1 && words.map { it[0] }.joinToString("").startsWith(q) -> 3
      t.contains(q) -> 4
      parts.isNotEmpty() && parts.all { it in t } -> 5
      else -> similar(parts, words)
    }
  }

  /** The best of a title and its other names (which count a little less). */
  fun score(query: String, title: String, also: List<String>): Int? {
    val own = score(query, title)
    val other = also.mapNotNull { score(query, it) }.minOrNull()?.let { if (it < SIMILAR) minOf(it + 2, SIMILAR - 1) else it + 2 }
    return listOfNotNull(own, other).minOrNull()
  }

  private val SEPARATORS = Regex("[^\\p{L}\\p{N}]+")

  private fun similar(parts: List<String>, words: List<String>): Int? {
    if (parts.isEmpty()) return null
    var sum = 0
    for (p in parts) {
      val allowed = when { p.length >= 7 -> 2; p.length >= 4 -> 1; else -> 0 }
      val typo = words.minOfOrNull { w -> prefixDistance(p, w, allowed) } ?: return null
      sum += when {
        typo <= allowed -> typo
        p.length >= 4 && words.any { leftOut(p, it) } -> 3
        else -> return null
      }
    }
    return SIMILAR + sum
  }

  /** Typing mistakes between [a] and the start of [w] (swapped neighbours count once). */
  private fun prefixDistance(a: String, w: String, limit: Int): Int {
    if (w.length < a.length - limit) return Int.MAX_VALUE
    val b = w.take(a.length + limit)
    var before = IntArray(0)
    var prev = IntArray(b.length + 1) { it }
    for (i in 1..a.length) {
      val cur = IntArray(b.length + 1)
      cur[0] = i
      for (j in 1..b.length) {
        val same = a[i - 1] == b[j - 1]
        cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (same) 0 else 1)
        if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) cur[j] = minOf(cur[j], before[j - 2] + 1)
      }
      before = prev
      prev = cur
    }
    return prev.min() // the rest of the word may still be typed
  }

  /** "scrnsht" in "screenshot": same first letter, the others in order, not too many missing. */
  private fun leftOut(p: String, w: String): Boolean {
    if (w.length < p.length || w[0] != p[0] || w.length > p.length * 2) return false
    var i = 0
    for (c in w) if (i < p.length && c == p[i]) i++
    return i == p.length
  }
}
