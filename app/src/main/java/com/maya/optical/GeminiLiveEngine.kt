package com.maya.optical

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * Native Android Gemini Live WebSocket engine (Dec 2026 official format):
 * - Tries `gemini-live-1` -> `gemini-4-live` -> `gemini-2.5-flash-native-audio-preview-12-2025`
 * - Zero 3-RPM TTS cap, zero browser popup, instant barge-in interruption
 * - 16 kHz PCM16 mic upload (`realtimeInput.audio`) + 24 kHz PCM16 speaker playback
 * - Word-synced live captions via `outputAudioTranscription`
 */
class GeminiLiveEngine {

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val candidates = listOf(
        "models/gemini-live-1",
        "models/gemini-4-live",
        "models/gemini-2.5-flash-native-audio-preview-12-2025"
    )

    @Volatile private var liveWs: WebSocket? = null
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var player: AudioTrack? = null
    @Volatile private var streaming = false
    @Volatile private var setupComplete = false
    @Volatile private var activeTranscript = StringBuilder()

    private var timeoutRunnable: Runnable? = null

    fun connect(
        apiKey: String,
        voiceName: String,
        memories: List<String>,
        autoGreet: Boolean,
        onState: (connected: Boolean, speaking: Boolean, caption: String) -> Unit,
        onAmplitude: (Float) -> Unit
    ) {
        if (apiKey.isBlank()) {
            onState(false, false, "")
            return
        }
        tryCandidate(0, apiKey, voiceName, memories, autoGreet, onState, onAmplitude)
    }

    private fun tryCandidate(
        idx: Int,
        apiKey: String,
        voiceName: String,
        memories: List<String>,
        autoGreet: Boolean,
        onState: (Boolean, Boolean, String) -> Unit,
        onAmplitude: (Float) -> Unit
    ) {
        disconnect()
        if (idx >= candidates.size) {
            onState(false, false, "Couldn't reach Gemini Live. Check key or internet.")
            return
        }

        val model = candidates[idx]
        val shortName = model.removePrefix("models/")
        onState(false, false, "Connecting ($shortName)...")

        val memBlock = if (memories.isEmpty()) "" else {
            "\nConfirmed facts about the user:\n" + memories.joinToString("\n") { "- $it" }
        }

        val systemText =
            "You are Maya, a warm, witty, human-sounding female best friend. Speak naturally with real pauses, warmth, and emotion—never robotic and never say 'How can I assist you?'. " +
                "Automatically match whatever language or accent the user speaks or asks for: English (Indian, British, American, Australian), Telugu, Hindi, Tamil, Malayalam, Urdu, Bengali, or Assamese. Keep everyday replies crisp and natural.$memBlock"

        val url =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$apiKey"
        val req = Request.Builder().url(url).build()

        setupComplete = false
        val ws = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val setup = JSONObject().put(
                    "setup",
                    JSONObject()
                        .put("model", model)
                        .put(
                            "generationConfig",
                            JSONObject()
                                .put("responseModalities", JSONArray().put("AUDIO"))
                                .put(
                                    "speechConfig",
                                    JSONObject().put(
                                        "voiceConfig",
                                        JSONObject().put(
                                            "prebuiltVoiceConfig",
                                            JSONObject().put("voiceName", voiceName)
                                        )
                                    )
                                )
                        )
                        .put("outputAudioTranscription", JSONObject())
                        .put(
                            "systemInstruction",
                            JSONObject().put(
                                "parts",
                                JSONArray().put(JSONObject().put("text", systemText))
                            )
                        )
                )
                webSocket.send(setup.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleFrame(text, autoGreet, onState, onAmplitude) {
                    if (!setupComplete && liveWs === webSocket) {
                        clearTimeout()
                        tryCandidate(idx + 1, apiKey, voiceName, memories, autoGreet, onState, onAmplitude)
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!setupComplete && liveWs === webSocket) {
                    clearTimeout()
                    mainHandler.post {
                        tryCandidate(idx + 1, apiKey, voiceName, memories, autoGreet, onState, onAmplitude)
                    }
                } else if (liveWs === webSocket) {
                    onAmplitude(0f)
                    onState(false, false, "Connection lost. Tap mic to reconnect.")
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (liveWs === webSocket) {
                    stopAudio()
                    onAmplitude(0f)
                    if (!setupComplete && code != 1000 && idx + 1 < candidates.size) {
                        clearTimeout()
                        mainHandler.post {
                            tryCandidate(idx + 1, apiKey, voiceName, memories, autoGreet, onState, onAmplitude)
                        }
                    } else if (code != 1000 && reason.isNotBlank()) {
                        onState(false, false, "Closed ($code): $reason")
                    }
                }
            }
        })

        liveWs = ws
        clearTimeout()
        val r = Runnable {
            if (!setupComplete && liveWs === ws) {
                ws.close(1000, "timeout")
                tryCandidate(idx + 1, apiKey, voiceName, memories, autoGreet, onState, onAmplitude)
            }
        }
        timeoutRunnable = r
        mainHandler.postDelayed(r, 7000)
    }

    private fun handleFrame(
        raw: String,
        autoGreet: Boolean,
        onState: (Boolean, Boolean, String) -> Unit,
        onAmplitude: (Float) -> Unit,
        onModelError: () -> Unit
    ) {
        try {
            val json = JSONObject(raw)
            if (json.has("error")) {
                onModelError()
                return
            }
            if (json.has("setupComplete")) {
                setupComplete = true
                clearTimeout()
                initPlayback()
                startMic(onAmplitude)
                if (autoGreet) {
                    sendText("Greet the user warmly as Maya in one short, natural sentence right now—like a real friend.")
                } else {
                    onState(true, false, "Live.")
                }
                return
            }

            val sc = json.optJSONObject("serverContent") ?: return
            if (sc.optBoolean("interrupted", false)) {
                runCatching {
                    player?.pause()
                    player?.flush()
                    player?.play()
                }
                activeTranscript = StringBuilder()
                onAmplitude(0f)
                onState(true, false, "")
                return
            }

            val trans = sc.optJSONObject("outputTranscription")?.optString("text", "").orEmpty()
            if (trans.isNotEmpty()) {
                activeTranscript.append(trans)
                onState(true, true, activeTranscript.toString().trim())
            }

            val parts = sc.optJSONObject("modelTurn")?.optJSONArray("parts")
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                    val mime = inline.optString("mimeType", "")
                    val b64 = inline.optString("data", "")
                    if (b64.isNotBlank() && mime.contains("audio", ignoreCase = true)) {
                        val pcm = Base64.decode(b64, Base64.DEFAULT)
                        player?.write(pcm, 0, pcm.size)
                        onAmplitude(level(pcm))
                    }
                }
            }

            if (sc.optBoolean("turnComplete", false)) {
                val finalLine = activeTranscript.toString().trim()
                activeTranscript = StringBuilder()
                onAmplitude(0f)
                onState(true, false, finalLine)
            }
        } catch (_: Exception) {
        }
    }

    fun sendText(text: String): Boolean {
        val ws = liveWs ?: return false
        if (!setupComplete) return false
        activeTranscript = StringBuilder()
        val payload = JSONObject().put(
            "realtimeInput",
            JSONObject().put("text", text)
        )
        return ws.send(payload.toString())
    }

    private fun initPlayback() {
        val rate = 24000
        val minBuf = AudioTrack.getMinBufferSize(
            rate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4800)

        player = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
            .apply { play() }
    }

    @SuppressLint("MissingPermission")
    private fun startMic(onAmplitude: (Float) -> Unit) {
        val rate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            rate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3200)

        val rec = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                rate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
        }.getOrNull() ?: return

        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return
        }

        recorder = rec
        streaming = true
        rec.startRecording()

        thread(name = "maya-live-mic") {
            val buf = ByteArray(3200)
            while (streaming && liveWs != null) {
                val read = rec.read(buf, 0, buf.size)
                if (read > 0) {
                    val chunk = buf.copyOf(read)
                    val lv = level(chunk)
                    if (lv > 0.05f) onAmplitude(lv)
                    val b64 = Base64.encodeToString(chunk, Base64.NO_WRAP)
                    val msg = JSONObject().put(
                        "realtimeInput",
                        JSONObject().put(
                            "audio",
                            JSONObject()
                                .put("data", b64)
                                .put("mimeType", "audio/pcm;rate=16000")
                        )
                    )
                    liveWs?.send(msg.toString())
                }
            }
        }
    }

    private fun level(pcm16: ByteArray): Float {
        var sum = 0L
        val count = pcm16.size / 2
        if (count == 0) return 0f
        var i = 0
        while (i + 1 < pcm16.size) {
            val lo = pcm16[i].toInt() and 0xFF
            val hi = pcm16[i + 1].toInt()
            sum += abs((hi shl 8) or lo)
            i += 2
        }
        return (sum.toFloat() / count / 8500f).coerceIn(0f, 1f)
    }

    private fun clearTimeout() {
        timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        timeoutRunnable = null
    }

    private fun stopAudio() {
        streaming = false
        runCatching { recorder?.stop(); recorder?.release() }
        recorder = null
        runCatching { player?.stop(); player?.release() }
        player = null
    }

    fun disconnect() {
        clearTimeout()
        setupComplete = false
        stopAudio()
        liveWs?.close(1000, "closed")
        liveWs = null
    }
}
