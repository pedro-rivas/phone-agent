package com.phoneagent.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.phoneagent.data.Settings
import java.util.Locale

/**
 * Thin wrapper over Android's SpeechRecognizer for dictating a task. Must be used on the main
 * thread. Speech is handled by the phone's speech service (usually Google's), not by Claude.
 */
class VoiceInput(private val context: Context, private val listener: Listener) {

    interface Listener {
        /** Microphone is open. */
        fun onListening() {}
        /** Input loudness, 0..1, for the listening animation. */
        fun onLevel(level: Float) {}
        fun onPartial(text: String) {}
        fun onResult(text: String)
        fun onError(message: String)
    }

    private var recognizer: SpeechRecognizer? = null

    var isListening = false
        private set

    fun start() {
        if (!hasPermission(context)) {
            listener.onError(NEED_PERMISSION)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            listener.onError("Speech recognition isn't available on this phone.")
            return
        }
        cancel()
        val r = SpeechRecognizer.createSpeechRecognizer(context)
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { isListening = true; listener.onListening() }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) = listener.onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { listener.onLevel(0f) }
            override fun onPartialResults(partialResults: Bundle?) {
                best(partialResults)?.let { listener.onPartial(it) }
            }
            override fun onResults(results: Bundle?) {
                isListening = false
                val text = best(results)
                if (text.isNullOrBlank()) listener.onError(NO_MATCH) else listener.onResult(text)
                release()
            }
            override fun onError(error: Int) {
                isListening = false
                listener.onError(message(error))
                release()
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            applyLanguage(this, Settings(context).voiceLanguage)
        }
        recognizer = r
        r.startListening(intent)
    }

    /** Stop listening and deliver what was heard so far. */
    fun stop() { recognizer?.stopListening() }

    /** Stop and discard. */
    fun cancel() {
        isListening = false
        recognizer?.cancel()
        release()
    }

    private fun release() {
        recognizer?.destroy()
        recognizer = null
    }

    private fun best(b: Bundle?): String? =
        b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }

    companion object {
        /** Mic language options, cycled by the language chip. */
        val LANGUAGES = listOf(AUTO, "es-MX", "en-US")
        const val AUTO = "auto"
        private val DETECT = arrayListOf("en-US", "es-MX")

        fun label(language: String): String = when {
            language == AUTO -> "Auto"
            language.startsWith("es") -> "Español"
            language.startsWith("en") -> "English"
            else -> language
        }

        fun next(language: String): String = LANGUAGES[(LANGUAGES.indexOf(language) + 1) % LANGUAGES.size]

        /**
         * Without a language the recognizer only uses the phone's language, so Spanish came out
         * as English words. A fixed language is forced; auto lets it detect English or Spanish.
         */
        internal fun applyLanguage(intent: Intent, language: String) {
            if (language != AUTO) {
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language)
                intent.putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, true)
                return
            }
            val phone = Locale.getDefault().toLanguageTag()
            val primary = DETECT.firstOrNull { it.take(2) == phone.take(2) } ?: DETECT.first()
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, primary)
            // Google's recognizer listens for these languages too.
            intent.putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", DETECT.filter { it != primary }.toTypedArray())
            if (Build.VERSION.SDK_INT >= 34) {
                intent.putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES, DETECT)
                intent.putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_BALANCED)
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES, DETECT)
            }
        }

        const val NEED_PERMISSION = "Allow microphone access to speak tasks."
        const val NO_MATCH = "I didn't catch that. Tap the mic and try again."

        fun hasPermission(context: Context) =
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        fun message(error: Int): String = when (error) {
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> NO_MATCH
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> NEED_PERMISSION
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                "Voice input needs an internet connection."
            SpeechRecognizer.ERROR_AUDIO -> "The microphone isn't working."
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Voice input is busy. Try again in a moment."
            SpeechRecognizer.ERROR_CLIENT -> "Voice input was cancelled."
            else -> "Voice input failed (error $error)."
        }
    }
}
