package org.opendarts.app

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/** Reads out the scores with the voice built into the phone, so it works offline and adds nothing to the download. */
class Caller(app: Context) {
    var on = true
    private var ready = false
    private val voice: TextToSpeech = TextToSpeech(app) { status -> if (status == TextToSpeech.SUCCESS) setUp() }

    private fun setUp() {
        val ok = listOf(Locale.UK, Locale.US, Locale.ENGLISH).firstOrNull { voice.isLanguageAvailable(it) >= TextToSpeech.LANG_AVAILABLE }
        ok?.let { voice.language = it }
        voice.setSpeechRate(1.05f)
        ready = true
    }
    fun say(t: String) { if (on && ready) voice.speak(t, TextToSpeech.QUEUE_FLUSH, null, "caller") }
}
