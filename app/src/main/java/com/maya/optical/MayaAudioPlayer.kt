package com.maya.optical

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.util.Base64
import java.util.concurrent.Executors

/**
 * Shared singleton native Android AudioTrack 24kHz MONO PCM_16BIT loudspeaker player.
 * Requests AudioFocus on USAGE_MEDIA so OPPO ColorOS NEVER auto-mutes background playback!
 */
class MayaAudioPlayer {

    companion object {
        val shared: MayaAudioPlayer by lazy { MayaAudioPlayer() }
    }

    private val sampleRate = 24000
    private val executor = Executors.newSingleThreadExecutor()
    private var track: AudioTrack? = null
    private var focusGranted = false
    @Volatile var lastAudioWriteMs: Long = 0L
        private set

    fun isRecentlyPlaying(tailMs: Long = 380L): Boolean =
        (System.currentTimeMillis() - lastAudioWriteMs) < tailMs

    fun requestFocus(ctx: Context) {
        if (focusGranted) return
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (am.mode != AudioManager.MODE_NORMAL) am.mode = AudioManager.MODE_NORMAL
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .build()
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            }
            focusGranted = true
        } catch (_: Throwable) {}
    }

    private fun ensureTrack(): AudioTrack {
        track?.let {
            if (it.state == AudioTrack.STATE_INITIALIZED) {
                if (it.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    try { it.play() } catch (_: Throwable) {}
                }
                return it
            }
        }
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)
        val bufSize = minBuf * 4
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(bufSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        try { t.setVolume(AudioTrack.getMaxVolume()) } catch (_: Throwable) {}
        t.play()
        track = t
        return t
    }

    fun enqueueBase64Pcm(b64: String) {
        executor.execute {
            try {
                val bytes = Base64.decode(b64, Base64.DEFAULT)
                if (bytes.isEmpty()) return@execute
                val t = ensureTrack()
                lastAudioWriteMs = System.currentTimeMillis()
                var offset = 0
                while (offset < bytes.size) {
                    val chunk = minOf(2048, bytes.size - offset)
                    val written = t.write(bytes, offset, chunk, AudioTrack.WRITE_BLOCKING)
                    if (written <= 0) break
                    offset += written
                    lastAudioWriteMs = System.currentTimeMillis()
                }
            } catch (_: Throwable) {}
        }
    }

    fun stopAndFlush() {
        lastAudioWriteMs = 0L
        executor.execute {
            try {
                track?.pause()
                track?.flush()
                track?.play()
            } catch (_: Throwable) {}
        }
    }

    fun release() {
        // Keep shared singleton alive across Activity <-> Service handoffs; just flush cleanly!
        stopAndFlush()
    }
}
