package com.a11yskip.app.service

import android.content.Context
import android.os.SystemClock
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale

/**
 * Speech output for the overlay.
 *
 * TalkBack already owns the screen reader role, so this deliberately asks for transient
 * ducking rather than exclusive focus: the goal is to be heard *alongside* TalkBack, not
 * to silence it mid-sentence.
 */
class Speaker(private val context: Context) {

    private var engine: TextToSpeech? = null

    // A page can fire several events for the same panel. Repeating the same sentence
    // makes the app sound broken, so an identical line inside the window is dropped.
    private var lastText: String = ""
    private var lastAt: Long = 0L
    private var ready = false
    private var pending: String? = null

    private val audioManager = context.getSystemService(AudioManager::class.java)

    private val focusRequest: AudioFocusRequest by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .build()
    }

    fun start() {
        if (engine != null) return
        engine = TextToSpeech(context) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                engine?.language = Locale.SIMPLIFIED_CHINESE
                engine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        Log.i(TAG, "utterance start")
                    }

                    override fun onDone(utteranceId: String?) {
                        Log.i(TAG, "utterance done")
                    }

                    @Deprecated("kept for API level parity")
                    override fun onError(utteranceId: String?) {
                        Log.w(TAG, "utterance error id=$utteranceId")
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        Log.w(TAG, "utterance error id=$utteranceId code=$errorCode")
                    }
                })
                pending?.let { speak(it) }
                pending = null
            } else {
                Log.w(TAG, "tts init failed: $status")
                pending = null
            }
        }
    }

    fun speak(text: String) {
        val now = SystemClock.elapsedRealtime()
        if (text == lastText && now - lastAt < REPEAT_WINDOW_MS) return
        lastText = text
        lastAt = now

        if (text.isBlank()) return
        val tts = engine
        if (!ready || tts == null) {
            // Speaking before init finishes is common on the first event; queue one line.
            pending = text
            return
        }
        val focus = audioManager?.requestAudioFocus(focusRequest)
        val rc = tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE_ID)
        Log.i(TAG, "speak rc=$rc focus=$focus len=${text.length} lang=${tts.voice?.locale}")
    }

    fun shutdown() {
        engine?.stop()
        engine?.shutdown()
        engine = null
        ready = false
    }

    private companion object {
        private const val REPEAT_WINDOW_MS = 30_000L
        const val TAG = "Speaker"
        const val UTTERANCE_ID = "a11y-skip"
    }
}
