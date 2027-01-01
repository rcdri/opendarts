package org.opendarts.app

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import org.opendarts.play.clips
import java.util.Locale

/** Reads out the scores with Kasane Teto's voice, from recordings in the app. The phone's own voice says whatever was never recorded. */
class Caller(private val app: Context) {
    var on = true
        set(v) { field = v; if (!v) stop() }
    private var ready = false
    private var playing = emptyList<MediaPlayer>()
    private val sound = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val voice: TextToSpeech = TextToSpeech(app) { status -> if (status == TextToSpeech.SUCCESS) setUp() }

    private fun setUp() {
        val ok = listOf(Locale.UK, Locale.US, Locale.ENGLISH).firstOrNull { voice.isLanguageAvailable(it) >= TextToSpeech.LANG_AVAILABLE }
        ok?.let { voice.language = it }
        voice.setSpeechRate(1.05f)
        ready = true
    }
    private fun stop() { playing.forEach { it.release() }; playing = emptyList(); if (ready) voice.stop() }
    fun say(t: String) {
        if (!on) return
        stop()
        if (!play(clips(t)) && ready) voice.speak(t, TextToSpeech.QUEUE_FLUSH, null, "caller")
    }
    private fun play(names: List<String>?): Boolean {
        if (names == null) return false
        val all = mutableListOf<MediaPlayer>()
        try {
            for (n in names) {
                val p = MediaPlayer(); all += p
                p.setAudioAttributes(sound)
                app.assets.openFd("teto/$n.mp3").use { p.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
                p.prepare()
            }
            all.zipWithNext { a, b -> a.setNextMediaPlayer(b) } // without a pause, so "one hundred and" "forty" is one phrase
            all.lastOrNull()?.setOnCompletionListener { if (playing === all) stop() }
            playing = all
            all.firstOrNull()?.start()
            return true
        } catch (_: Exception) { // some phones cannot open one more player
            all.forEach { it.release() }
            return false
        }
    }
}
