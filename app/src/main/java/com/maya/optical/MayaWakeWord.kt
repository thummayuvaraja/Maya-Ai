package com.maya.optical

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

/**
 * Optional wake-word listener ("Hey Maya", "Hi Maya", "Hello Maya").
 * Strictly OFF by default — runs ONLY when the user explicitly toggles Wake Word ON.
 */
class MayaWakeWord(
    private val ctx: Context,
    private val onWake: () -> Unit
) {
    private var recognizer: SpeechRecognizer? = null
    private val handler = Handler(Looper.getMainLooper())
    @Volatile var enabled: Boolean = false
        private set

    fun setEnabled(on: Boolean): Boolean {
        enabled = on
        handler.removeCallbacksAndMessages(null)
        if (!on) {
            destroyRecognizer()
            return true
        }
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
            enabled = false
            return false
        }
        handler.post { startListeningLoop() }
        return true
    }

    private fun startListeningLoop() {
        if (!enabled) return
        destroyRecognizer()
        val sr = SpeechRecognizer.createSpeechRecognizer(ctx)
        recognizer = sr
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                val hit = list.any { s ->
                    val low = s.lowercase(Locale.ROOT)
                    low.contains("hey maya") || low.contains("hi maya") || low.contains("hello maya") || low == "maya"
                }
                if (hit) {
                    onWake()
                }
                if (enabled) handler.postDelayed({ startListeningLoop() }, 900L)
            }
            override fun onError(error: Int) {
                if (enabled) handler.postDelayed({ startListeningLoop() }, 1500L)
            }
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }
        try { sr.startListening(intent) } catch (_: Throwable) {}
    }

    private fun destroyRecognizer() {
        try {
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (_: Throwable) {}
        recognizer = null
    }
}
