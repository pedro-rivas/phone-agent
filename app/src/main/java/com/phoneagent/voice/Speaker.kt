package com.phoneagent.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID

/** Says text out loud with the phone's text-to-speech engine. Create once, call [shutdown] at the end. */
class Speaker(private val context: Context) {

    private var tts: TextToSpeech? = null
    private var ready: CompletableDeferred<Boolean>? = null
    private val pending = mutableMapOf<String, CompletableDeferred<Boolean>>()

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private fun engine(): CompletableDeferred<Boolean> {
        ready?.let { return it }
        val d = CompletableDeferred<Boolean>()
        ready = d
        tts = TextToSpeech(context.applicationContext) { status -> d.complete(status == TextToSpeech.SUCCESS) }.apply {
            setAudioAttributes(attributes)
            setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String) {}
                override fun onDone(utteranceId: String) { synchronized(pending) { pending.remove(utteranceId) }?.complete(true) }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String) { synchronized(pending) { pending.remove(utteranceId) }?.complete(false) }
                override fun onError(utteranceId: String, errorCode: Int) { onError(utteranceId) }
            })
        }
        return d
    }

    /**
     * Speaks [text] and suspends until it has been said. [language] is a BCP-47 tag such as
     * "es-MX"; null uses the phone's language. Returns an error message, or null on success.
     */
    suspend fun speak(text: String, language: String?): String? {
        val ok = withTimeoutOrNull(5_000) { engine().await() } ?: false
        val t = tts
        if (!ok || t == null) return "Text-to-speech isn't available on this phone."
        val locale = language?.takeIf { it.isNotBlank() }?.let { Locale.forLanguageTag(it) } ?: Locale.getDefault()
        val langResult = t.setLanguage(locale)
        if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
            t.setLanguage(Locale.getDefault())
        }
        val audio = context.getSystemService(AudioManager::class.java)
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes).build()
        audio?.requestAudioFocus(focus)
        try {
            val id = UUID.randomUUID().toString()
            val done = CompletableDeferred<Boolean>()
            synchronized(pending) { pending[id] = done }
            if (t.speak(text, TextToSpeech.QUEUE_ADD, null, id) != TextToSpeech.SUCCESS) {
                synchronized(pending) { pending.remove(id) }
                return "Text-to-speech failed."
            }
            // Roughly 15 characters a second, plus slack; never block the run for long.
            val limit = (text.length * 100L + 5_000L).coerceAtMost(60_000L)
            return when (withTimeoutOrNull(limit) { done.await() }) {
                false -> "Text-to-speech failed."
                else -> null
            }
        } finally {
            audio?.abandonAudioFocusRequest(focus)
        }
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        ready = null
    }
}
