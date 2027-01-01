package org.opendarts.play

import kotlin.test.Test
import kotlin.test.assertEquals

class ClipsTest {
    // the same list is in app/test/clips.test.ts
    private val calls = listOf(
        "0" to "0", "26" to "26", "100" to "100", "101" to "100and 1", "179" to "100and 79", "180" to "180", "181" to null, "No score" to "no-score", "Ana, you require 40" to "you-require 40",
        "J. Smith, you require 32, you require 170" to "you-require 100and 70", "Game shot, and the match, Ana" to "game-shot", "No score wins" to "game-over", "It is a draw" to "draw",
        "Dart fell out" to "fell-out", "Dart fell out. 60" to "fell-out 60", "Dart fell out. Ana, you require 121" to "fell-out you-require 100and 21", "Shanghai!" to "shanghai", "Shanghai! +100" to "shanghai 100",
        "Hole in one!" to "hole-in-one", "5 strokes" to "5 strokes", "121 out!" to "100and 21 out", "40 missed" to "40 missed", "Gotcha!" to "gotcha", "Too many" to "too-many", "constructor" to null, "Something new" to null, "" to "",
    )
    @Test fun knowsWhichRecordingsMakeUpACall() { for ((t, c) in calls) assertEquals(c, clips(t)?.joinToString(" "), t) }
}
