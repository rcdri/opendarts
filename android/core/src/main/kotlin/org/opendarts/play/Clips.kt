package org.opendarts.play

private val FIXED = mapOf(
    "No score" to "no-score", "It is a draw" to "draw", "Dart fell out" to "fell-out", "Leg won" to "leg-won", "Set won" to "set-won", "Halved" to "halved", "Shanghai!" to "shanghai",
    "Hole in one!" to "hole-in-one", "Out" to "out", "Armed" to "armed", "Too many" to "too-many", "Gotcha!" to "gotcha", "Bust" to "bust",
)
private val TWO = Regex("(Dart fell out|Shanghai!)\\.? (.+)", RegexOption.DOT_MATCHES_ALL)
private val NUMBER = Regex("(?:(.*), you require )?(\\d{1,4})(?: (strokes|out!|missed))?", RegexOption.DOT_MATCHES_ALL)
private fun number(n: Int) = if (n <= 100 || n == 180) listOf("$n") else if (n <= 180) listOf("100and", "${n - 100}") else null

/** Which recordings make up a call, or null when something in it was never recorded. They are made by voice/teto.py. */
fun clips(text: String): List<String>? {
    if (text.isEmpty()) return emptyList()
    TWO.matchEntire(text)?.let { m -> return (clips(m.groupValues[1]) ?: return null) + (clips(m.groupValues[2].removePrefix("+")) ?: return null) }
    FIXED[text]?.let { return listOf(it) }
    // names cannot be recorded ahead, so they are left out: the screen shows whose turn it is
    if (text.startsWith("Game shot, and the match")) return listOf("game-shot")
    if (text.endsWith(" wins")) return listOf("game-over")
    val m = NUMBER.matchEntire(text) ?: return null; val n = number(m.groupValues[2].toInt()) ?: return null; val after = m.groupValues[3]
    return (if (m.groups[1] == null) emptyList() else listOf("you-require")) + n + (if (after.isEmpty()) emptyList() else listOf(after.removeSuffix("!")))
}
