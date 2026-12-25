package com.maya.optical

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Base64
import java.util.concurrent.Executors

/**
 * Pure native Android AudioTrack 24kHz MONO PCM_16BIT MODE_STREAM loudspeaker player.
 * Forces full gain (1.0f), resumes PLAYSTATE_PLAYING reliably after flush/interrupts,
 * and eliminates silent earpiece routing on OPPO ColorOS.
 */
class MayaAudioPlayer {
    private val sampleRate = 24000
    private val executor = Executors.newSingleThreadExecutor()
    private var track: AudioTrack? = null
    @Volatile var lastAudioWriteMs: Long = 0L
        private set

    fun isRecentlyPlaying(tailMs: Long = 450L): Boolean =
        (System.currentTimeMillis() - lastAudioWriteMs) < tailMs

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
        lastAudioWriteMs = 0L
        executor.execute {
            try {
                track?.stop()
                track?.release()
            } catch (_: Throwable) {}
            track = null
        }
        executor.shutdown()
    }
}
