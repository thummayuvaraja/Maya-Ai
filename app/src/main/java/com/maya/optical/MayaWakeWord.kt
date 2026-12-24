package com.maya.optical

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

/**
 * Silent, fast wake-word listener ("Hey Maya", "Hi Maya", "Hello Maya").
 * - Uses partial results for <400ms instant wake.
 * - Silences ColorOS SpeechRecognizer start/stop beeps.
 * - Automatically yields the microphone whenever MayaLiveService or WebView live mic is active.
 */
class MayaWakeWord(
    private val ctx: Context,
    private val onWake: () -> Unit
) {
    private var recognizer: SpeechRecognizer? = null
    private val handler = Handler(Looper.getMainLooper())
    private val audioManager = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    @Volatile var enabled: Boolean = false
        private set
    @Volatile var pausedForLive: Boolean = false
        private set
    private var lastWakeMs = 0L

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

    fun setPausedForLiveSession(paused: Boolean) {
        pausedForLive = paused
        handler.removeCallbacksAndMessages(null)
        if (paused) {
            destroyRecognizer()
        } else if (enabled) {
            handler.postDelayed({ startListeningLoop() }, 700L)
        }
    }

    private fun isMayaWakePhrase(candidates: List<String>): Boolean {
        return candidates.any { raw ->
            val low = raw.lowercase(Locale.ROOT).trim()
            low.contains("hey maya") ||
                low.contains("hi maya") ||
                low.contains("hello maya") ||
                low.contains("ok maya") ||
                low.contains("wake up maya") ||
                low.contains("hey mya") ||
                low.contains("hey mia") ||
                low == "maya"
        }
    }

    private fun muteBeepWindow(runStart: () -> Unit) {
        val mutedNotif = tryMute(AudioManager.STREAM_NOTIFICATION)
        val mutedSys = tryMute(AudioManager.STREAM_SYSTEM)
        runStart()
        handler.postDelayed({
            if (mutedNotif) tryUnmute(AudioManager.STREAM_NOTIFICATION)
            if (mutedSys) tryUnmute(AudioManager.STREAM_SYSTEM)
        }, 260L)
    }

    private fun tryMute(stream: Int): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !audioManager.isStreamMute(stream)) {
                audioManager.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, 0)
                true
            } else false
        } catch (_: Throwable) { false }
    }

    private fun tryUnmute(stream: Int) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                audioManager.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0)
            }
        } catch (_: Throwable) {}
    }

    private fun startListeningLoop() {
        if (!enabled || pausedForLive || MayaLiveService.isRunning || MainActivity.webLiveRunning) {
            destroyRecognizer()
            if (enabled) handler.postDelayed({ startListeningLoop() }, 1800L)
            return
        }
        destroyRecognizer()
        val sr = SpeechRecognizer.createSpeechRecognizer(ctx)
        recognizer = sr
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onPartialResults(partialResults: Bundle?) {
                val list = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                if (isMayaWakePhrase(list)) triggerWake()
            }

            override fun onResults(results: Bundle?) {
                val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                if (isMayaWakePhrase(list)) {
                    triggerWake()
                } else if (enabled && !pausedForLive) {
                    handler.postDelayed({ startListeningLoop() }, 450L)
                }
            }

            override fun onError(error: Int) {
                destroyRecognizer()
                val delay = when (error) {
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                    SpeechRecognizer.ERROR_AUDIO -> 2200L
                    else -> 800L
                }
                if (enabled && !pausedForLive) {
                    handler.postDelayed({ startListeningLoop() }, delay)
                }
            }

            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
        }
        muteBeepWindow {
            try { sr.startListening(intent) } catch (_: Throwable) {}
        }
    }

    private fun triggerWake() {
        val now = System.currentTimeMillis()
        if (now - lastWakeMs < 2500L) return
        lastWakeMs = now
        pausedForLive = true
        destroyRecognizer()
        onWake()
    }

    private fun destroyRecognizer() {
        try {
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (_: Throwable) {}
        recognizer = null
    }
}
